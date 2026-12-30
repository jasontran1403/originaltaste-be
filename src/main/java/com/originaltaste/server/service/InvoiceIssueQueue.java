// src/main/java/com/nhatnam/server/service/InvoiceIssueQueue.java
package com.originaltaste.server.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.originaltaste.server.config.InvoiceIssueConfig;
import com.originaltaste.server.dto.InvoiceIssuePoolEvent;
import com.originaltaste.server.dto.InvoiceIssuePoolItem;
import com.originaltaste.server.einvoice.dto.EInvoiceRequestDto.BusinessBuyerInfo;
import com.originaltaste.server.entity.InvoiceIssueTask;
import com.originaltaste.server.repository.InvoiceIssueTaskRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 2026-12-30 (Phase #3) — Hàng đợi (pool) phát hành hóa đơn DÙNG CHUNG cho:
 *   - POS_SYNC     : đơn POS đồng bộ từ app Flutter (bản copy store 9)
 *   - POS_RETAIL   : đơn POS khách lẻ phát hành từ WEB
 *   - POS_BUSINESS : đơn POS khách có MST phát hành từ WEB
 *   - SALE         : đơn bán sỉ/lẻ phát hành từ WEB
 *
 * PERSIST vào bảng invoice_issue_task → sống sót qua restart.
 * eligibleAt = max(now + initialDelay(15'), maxPending + poolGap(2')) nên:
 *   đơn 1 phát hành sau 15', đơn 2 sau +2', đơn 3 sau +2' …
 *
 * Realtime: mỗi lần enqueue / phát hành xong → phát event qua WS tới
 * /topic/einvoice/issue-pool để UI cập nhật tức thì (thêm / bỏ đơn khỏi pool).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class InvoiceIssueQueue {

    public static final String WS_TOPIC = "/topic/einvoice/issue-pool";

    private final InvoiceIssueConfig config;
    private final InvoiceIssueTaskRepository taskRepo;
    private final SimpMessagingTemplate ws;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<PosInvoiceAutoIssueService> posSyncProvider;
    private final ObjectProvider<PosWebInvoiceIssueService>  posWebProvider;
    private final ObjectProvider<SaleInvoiceIssueService>    saleProvider;
    // Phase #18 — self-proxy: gọi method @Transactional qua đây để Spring AOP
    // áp transaction. Gọi this.method() trực tiếp (self-invocation) sẽ BỎ QUA
    // @Transactional → câu UPDATE `claim` chạy không có tx → TransactionRequiredException.
    // ObjectProvider nạp lười nên không gây circular dependency khi khởi tạo bean.
    private final ObjectProvider<InvoiceIssueQueue> selfProvider;

    private ScheduledExecutorService worker;
    private final AtomicBoolean running = new AtomicBoolean(false);

    @PostConstruct
    public void init() {
        worker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "invoice-issue-db-worker");
            t.setDaemon(true);
            return t;
        });
        long poll = Math.max(1_000L, config.getPollIntervalMillis());
        worker.scheduleWithFixedDelay(this::tick, poll, poll, TimeUnit.MILLISECONDS);
        long pending = taskRepo.countByStatus("PENDING");
        long processing = taskRepo.countByStatus("PROCESSING");
        log.info("[InvoiceQueue] khởi động — poll mỗi {}ms. {} PENDING, {} PROCESSING từ lần trước.",
                poll, pending, processing);
        if (processing > 0) selfProvider.getObject().rescueOrphanedProcessing();
    }

    // ════════════════════════════════════════════════════════════════
    // ENQUEUE
    // ════════════════════════════════════════════════════════════════

    /** POS đồng bộ (bản copy). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void submitPosJob(Long copyOrderId, String copyOrderCode,
                             BigDecimal amount, BigDecimal taxAmount) {
        enqueue("POS_SYNC", copyOrderId, copyOrderCode, amount, taxAmount, null);
    }

    /** Phát hành từ WEB (POS_RETAIL / POS_BUSINESS / SALE). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void submitWebJob(String kind, Long orderId, String orderCode,
                             BigDecimal amount, BigDecimal taxAmount, Object payload) {
        String payloadJson = null;
        if (payload != null) {
            try { payloadJson = objectMapper.writeValueAsString(payload); }
            catch (Exception e) { log.warn("[InvoiceQueue] serialize payload lỗi: {}", e.getMessage()); }
        }
        enqueue(kind, orderId, orderCode, amount, taxAmount, payloadJson);
    }

    private void enqueue(String kind, Long orderId, String orderCode,
                         BigDecimal amount, BigDecimal taxAmount, String payloadJson) {
        Optional<InvoiceIssueTask> existing = taskRepo.findFirstByCopyOrderIdAndStatusIn(
                orderId, List.of("PENDING", "PROCESSING"));
        if (existing.isPresent()) {
            log.info("[InvoiceQueue] đơn #{} ({}) đã có task #{} {} — không enqueue lại",
                    orderId, kind, existing.get().getId(), existing.get().getStatus());
            return;
        }
        long now = System.currentTimeMillis();
        long initialDelay = Math.max(0L, config.getInitialDelayMillis());
        long gap          = Math.max(0L, config.getPoolGapMillis());
        long maxPending   = taskRepo.findMaxPendingEligibleAt().orElse(0L);
        long eligibleAt   = Math.max(now + initialDelay, maxPending + gap);

        InvoiceIssueTask task = InvoiceIssueTask.builder()
                .copyOrderId(orderId)
                .copyOrderCode(orderCode)
                .kind(kind)
                .amount(amount)
                .taxAmount(taxAmount)
                .payloadJson(payloadJson)
                .status("PENDING")
                .eligibleAt(eligibleAt)
                .createdAt(now)
                .updatedAt(now)
                .attemptCount(0)
                .build();
        task = taskRepo.save(task);
        log.info("[InvoiceQueue] + {} đơn #{} ({}) — phát hành dự kiến {} (delay={}ms, gap={}ms)",
                kind, orderId, orderCode, java.time.Instant.ofEpochMilli(eligibleAt), initialDelay, gap);

        broadcast(InvoiceIssuePoolEvent.builder()
                .type("added")
                .item(InvoiceIssuePoolItem.of(task))
                .build());
    }

    // ════════════════════════════════════════════════════════════════
    // WORKER
    // ════════════════════════════════════════════════════════════════

    private void tick() {
        if (!running.compareAndSet(false, true)) return;
        try {
            long now = System.currentTimeMillis();
            List<InvoiceIssueTask> due = taskRepo.findDueForProcessing(now, PageRequest.of(0, 1));
            if (due.isEmpty()) return;
            InvoiceIssueTask task = due.get(0);
            // Phase #18 — qua self-proxy để @Transactional(REQUIRES_NEW) có hiệu lực.
            int claimed = selfProvider.getObject().tryClaimInNewTx(task.getId(), now);
            if (claimed <= 0) return;
            processClaimedTask(task.getId());
        } catch (Exception e) {
            log.error("[InvoiceQueue] tick lỗi: {}", e.getMessage(), e);
        } finally {
            running.set(false);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int tryClaimInNewTx(Long id, long now) {
        return taskRepo.claim(id, now);
    }

    private void processClaimedTask(Long taskId) {
        InvoiceIssueTask task = taskRepo.findById(taskId).orElse(null);
        if (task == null) return;
        boolean ok = false;
        String err = null;
        try {
            ok = dispatch(task);
        } catch (Exception e) {
            ok = false; err = e.getMessage();
            log.error("[InvoiceQueue] process task #{} ({}) đơn #{} lỗi: {}",
                    taskId, task.getKind(), task.getCopyOrderId(), e.getMessage(), e);
        }
        // Phase #18 — qua self-proxy để @Transactional có hiệu lực (save status).
        selfProvider.getObject().updateTaskStatus(taskId, ok ? "DONE" : "FAILED", err);

        // Realtime: phát hành xong (hoặc lỗi) → bỏ khỏi pool trên UI.
        broadcast(InvoiceIssuePoolEvent.builder()
                .type(ok ? "removed" : "failed")
                .id(taskId)
                .orderCode(task.getCopyOrderCode())
                .error(err)
                .build());
    }

    /** Dispatch theo kind. */
    private boolean dispatch(InvoiceIssueTask task) {
        String kind = task.getKind();
        Long orderId = task.getCopyOrderId();
        switch (kind == null ? "" : kind) {
            case "POS_SYNC":
                return posSyncProvider.getObject().issueOne(orderId);
            case "POS_RETAIL":
                return posWebProvider.getObject().issueRetail(orderId, parseBuyer(task.getPayloadJson()));
            case "POS_BUSINESS":
                return posWebProvider.getObject().issueBusiness(orderId, parseBuyer(task.getPayloadJson()));
            case "SALE":
                return saleProvider.getObject().issueFromPool(orderId, parseBuyer(task.getPayloadJson()));
            default:
                log.error("[InvoiceQueue] kind không hỗ trợ: {}", kind);
                return false;
        }
    }

    private BusinessBuyerInfo parseBuyer(String json) {
        if (json == null || json.isBlank()) return null;
        try { return objectMapper.readValue(json, BusinessBuyerInfo.class); }
        catch (Exception e) { log.warn("[InvoiceQueue] parse payload lỗi: {}", e.getMessage()); return null; }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void updateTaskStatus(Long taskId, String status, String err) {
        taskRepo.findById(taskId).ifPresent(t -> {
            t.setStatus(status);
            t.setFinishedAt(System.currentTimeMillis());
            t.setUpdatedAt(System.currentTimeMillis());
            if (err != null && !err.isBlank())
                t.setLastError(err.length() > 1000 ? err.substring(0, 1000) : err);
            taskRepo.save(t);
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void rescueOrphanedProcessing() {
        long cutoff = System.currentTimeMillis() - 10L * 60L * 1000L;
        List<InvoiceIssueTask> stuck = taskRepo.findAll().stream()
                .filter(t -> "PROCESSING".equals(t.getStatus()))
                .filter(t -> t.getStartedAt() != null && t.getStartedAt() < cutoff)
                .toList();
        for (InvoiceIssueTask t : stuck) {
            t.setStatus("PENDING");
            t.setUpdatedAt(System.currentTimeMillis());
            taskRepo.save(t);
            log.warn("[InvoiceQueue] rescue task #{} (đơn #{}) — PROCESSING quá lâu, reset PENDING",
                    t.getId(), t.getCopyOrderId());
        }
    }

    // ════════════════════════════════════════════════════════════════
    // POOL LISTING (REST dùng)
    // ════════════════════════════════════════════════════════════════

    @Transactional(readOnly = true)
    public List<InvoiceIssuePoolItem> getPool() {
        return taskRepo.findAllByStatusInOrderByEligibleAtAscIdAsc(List.of("PENDING", "PROCESSING"))
                .stream().map(InvoiceIssuePoolItem::of).toList();
    }

    /**
     * 2026-12-30 (Phase #4) — Có task đang PHÁT HÀNH (PROCESSING) cho đơn này
     * không? Dùng để chặn xóa đơn khi đang giữa chừng phát hành.
     */
    @Transactional(readOnly = true)
    public boolean isProcessing(Long orderId) {
        return !taskRepo.findByCopyOrderIdAndStatusIn(orderId, List.of("PROCESSING")).isEmpty();
    }

    /**
     * 2026-12-30 (Phase #4, siết Phase #7) — Hủy task trong pool của 1 đơn khi
     * người dùng XÓA đơn đồng bộ. Xóa cả PENDING lẫn PROCESSING (phòng đua: đúng
     * micro-giây worker vừa nhấc job ra). Mỗi task bị bỏ → phát WS "removed" để
     * pool trên UI cập nhật tức thì. Trả số task đã hủy.
     *
     * An toàn tuyệt đối chống phát hành đơn đã xóa KHÔNG chỉ dựa vào đây: worker
     * phát hành qua claimForIssue(copyId) = UPDATE ... WHERE id = copyId, nên khi
     * bản copy đã bị xóa thì UPDATE khớp 0 dòng → worker bỏ qua, KHÔNG phát hành.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int cancelByOrderId(Long orderId) {
        List<InvoiceIssueTask> tasks =
                taskRepo.findByCopyOrderIdAndStatusIn(orderId, List.of("PENDING", "PROCESSING"));
        for (InvoiceIssueTask t : tasks) {
            Long id = t.getId();
            String code = t.getCopyOrderCode();
            taskRepo.delete(t);
            broadcast(InvoiceIssuePoolEvent.builder()
                    .type("removed").id(id).orderCode(code).build());
            log.info("[InvoiceQueue] Hủy task #{} (đơn #{} {}) do xóa đơn đồng bộ — KHÔNG phát hành.",
                    id, orderId, code);
        }
        return tasks.size();
    }

    private void broadcast(InvoiceIssuePoolEvent event) {
        try { ws.convertAndSend(WS_TOPIC, event); }
        catch (Exception e) { log.warn("[InvoiceQueue] WS broadcast lỗi: {}", e.getMessage()); }
    }

    @PreDestroy
    public void shutdown() {
        if (worker != null) worker.shutdown();
    }

    // ────────────────────────────────────────────────────────────────
    // Legacy API — vài caller cũ (gift invoice, retry thủ công) vẫn gọi
    // submit(label, Runnable). Fire async, KHÔNG qua DB pool.
    // ────────────────────────────────────────────────────────────────
    @Deprecated
    public void submit(String label, Runnable action) {
        Thread t = new Thread(() -> {
            try { log.info("[InvoiceQueue][legacy] ▶ {}", label); action.run();
                log.info("[InvoiceQueue][legacy] ✓ {}", label); }
            catch (Exception e) { log.error("[InvoiceQueue][legacy] ✗ {}: {}", label, e.getMessage(), e); }
        }, "invoice-legacy-" + System.currentTimeMillis());
        t.setDaemon(true);
        t.start();
    }
}
