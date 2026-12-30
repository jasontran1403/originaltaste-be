// src/main/java/com/nhatnam/server/service/SaleInvoiceIssueService.java
package com.originaltaste.server.service;

import com.originaltaste.server.config.InvoiceIssueConfig;
import com.originaltaste.server.einvoice.ViettelEInvoiceConfig;
import com.originaltaste.server.einvoice.dto.EInvoiceRequestDto.EInvoiceResult;
import com.originaltaste.server.einvoice.dto.EInvoiceRequestDto.BusinessBuyerInfo;
import com.originaltaste.server.einvoice.service.InvoiceMailService;
import com.originaltaste.server.einvoice.service.SaleOrderEInvoiceService;
import com.originaltaste.server.einvoice.service.ViettelEInvoiceService;
import com.originaltaste.server.entity.Customer;
import com.originaltaste.server.entity.Order;
import com.originaltaste.server.repository.OrderRepository;
import com.originaltaste.server.repository.ProductRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class SaleInvoiceIssueService {

    private final OrderRepository orderRepo;
    private final ProductRepository productRepo;
    private final SaleOrderEInvoiceService saleInvoiceService;
    private final ViettelEInvoiceService einvoiceService;
    private final ViettelEInvoiceConfig viettelConfig;
    private final InvoiceIssueQueue issueQueue;
    private final InvoiceIssueConfig issueConfig;
    private final InvoiceMailService invoiceMailService;   // 2026-12-30: auto-mail sau phát hành
    private final ObjectProvider<SaleInvoiceIssueService> selfProvider;

    /**
     * Validate → đánh dấu đơn là QUEUED → đẩy vào hàng đợi.
     *
     * Không còn @Transactional(readOnly=true) như trước, vì bây giờ ta cần
     * ghi trạng thái QUEUED vào DB ngay tại đây (trước khi worker nhấc job
     * ra khỏi queue). FE nhờ đó thấy ngay "Đang chờ phát hành" sau khi bấm.
     *
     * Chống bấm trùng: bất kỳ trạng thái nào đang xử lý (QUEUED / ISSUING /
     * DRAFT / ISSUED) đều bị chặn — người dùng không thể đẩy thêm job rác
     * cho cùng một đơn.
     */
    @Transactional
    public void validateAndEnqueue(Long orderId) {
        Order order = orderRepo.findById(orderId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy đơn hàng"));

        String curStatus = order.getEInvoiceStatus();
        if ("ISSUED".equals(curStatus)
                && order.getEInvoiceNo() != null && !order.getEInvoiceNo().isBlank()) {
            throw new RuntimeException("Đơn đã có hóa đơn: " + order.getEInvoiceNo());
        }
        if ("QUEUED".equals(curStatus) || "ISSUING".equals(curStatus)) {
            throw new RuntimeException("Đơn đang chờ phát hành, vui lòng kéo xuống để làm mới.");
        }
        if ("DRAFT".equals(curStatus) && issueConfig.isSaleDraftOnly()) {
            throw new RuntimeException("Đơn đã có hóa đơn NHÁP trên Viettel, không phát hành lại.");
        }

        validateRequiredCodes(order);
        validateChronology(order);

        /* ─── Đánh dấu QUEUED ngay — hiển thị ở app ngay sau khi bấm ─── */
        order.setEInvoiceStatus("QUEUED");
        order.setUpdatedAt(System.currentTimeMillis());
        orderRepo.save(order);
        log.info("[SaleIssue] Đơn {} → eInvoiceStatus=QUEUED (persisted)",
                order.getOrderCode());

        boolean draft = issueConfig.isSaleDraftOnly();
        String label = "Sale " + (draft ? "NHÁP" : "phát hành") + " " + order.getOrderCode();

        /* Đẩy vào hàng đợi SAU khi transaction commit xong.
         *
         * Nếu gọi issueQueue.submit() trước commit, worker thread có thể chạy
         * tryClaim() ngay (UPDATE eInvoiceStatus='ISSUING') trước khi commit
         * QUEUED, rồi commit QUEUED sẽ GHI ĐÈ ISSUING — hậu quả là worker
         * chạy xong (DRAFT), nhưng FE có thể còn thấy QUEUED một lúc, hoặc
         * (đáng ngại hơn) một job thứ hai lọt qua check "QUEUED → chặn". */
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            issueQueue.submit(label,
                                    () -> selfProvider.getObject().processIssue(orderId, draft));
                        }
                    });
        } else {
            issueQueue.submit(label, () -> selfProvider.getObject().processIssue(orderId, draft));
        }
    }

    /**
     * 2026-12-30 (Phase #3) — Phát hành đơn sỉ/lẻ từ WEB → ĐƯA VÀO POOL dùng
     * chung (không phát hành ngay). Validate như validateAndEnqueue nhưng đẩy
     * vào DB pool (submitWebJob "SALE") để chung hàng đợi 15' với POS, và phát
     * hành THẬT (tự gửi CQT). Trả lại thời điểm phát hành dự kiến cho FE nếu cần.
     */
    @Transactional
    public void enqueueWebIssue(Long orderId, BusinessBuyerInfo buyerInfo) {
        Order order = orderRepo.findById(orderId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy đơn hàng"));

        String curStatus = order.getEInvoiceStatus();
        if ("ISSUED".equals(curStatus)
                && order.getEInvoiceNo() != null && !order.getEInvoiceNo().isBlank()) {
            throw new RuntimeException("Đơn đã có hóa đơn: " + order.getEInvoiceNo());
        }
        if ("QUEUED".equals(curStatus) || "ISSUING".equals(curStatus)) {
            throw new RuntimeException("Đơn đang chờ phát hành trong hàng đợi.");
        }
        validateRequiredCodes(order);
        validateChronology(order);

        order.setEInvoiceStatus("QUEUED");
        order.setUpdatedAt(System.currentTimeMillis());
        orderRepo.save(order);

        final Long id = order.getId();
        final String code = order.getOrderCode();
        final java.math.BigDecimal amount = order.getFinalAmount();
        final java.math.BigDecimal tax = order.getVatAmount();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() {
                    issueQueue.submitWebJob("SALE", id, code, amount, tax, buyerInfo);
                }
            });
        } else {
            issueQueue.submitWebJob("SALE", id, code, amount, tax, buyerInfo);
        }
        log.info("[SaleIssue] Đơn {} → QUEUED (web pool)", code);
    }

    private void validateRequiredCodes(Order order) {
        // Khách lẻ (đơn không gắn khách hàng) → cho qua, payload dùng mã mặc định KL_NTD.
        // Chỉ chặn khi đơn GẮN khách hàng đã đăng ký mà khách đó lại thiếu mã.
        Customer customer = order.getCustomer();
        if (customer != null && isBlank(customer.getCustomerCode())) {
            throw new RuntimeException("Khách hàng của đơn chưa có mã khách hàng. "
                    + "Vui lòng cập nhật mã khách hàng rồi phát hành lại.");
        }
    }

    private void validateChronology(Order order) {
        String series = viettelConfig.invoiceSeriesFor(false);
        Long latest = orderRepo.findMaxEInvoiceIssuedDateBySeries(
                series, order.getId() != null ? order.getId() : -1L);
        Long ts = order.getCreatedAt();
        if (latest != null && ts != null && ts < latest) {
            throw new RuntimeException("Đơn này tạo trước hóa đơn mới nhất của dải " + series
                    + ". Theo quy định, hóa đơn số sau không được có thời điểm lập sớm hơn số trước, "
                    + "nên hãy phát hành các đơn theo đúng thứ tự thời gian tạo đơn.");
        }
    }

    public void processIssue(Long orderId, boolean draft) {
        SaleInvoiceIssueService self = selfProvider.getObject();
        if (!self.tryClaim(orderId, draft)) {
            log.info("[SaleIssue] Bỏ qua đơn #{} — đã phát hành/đang xử lý (chống trùng).", orderId);
            return;
        }
        self.doProcessIssue(orderId, draft);
    }

    /**
     * 2026-12-30 (Phase #3) — Phát hành đơn sỉ/lẻ từ POOL dùng chung.
     * Luôn phát hành THẬT (draft=false) → tự gửi CQT + auto-mail.
     * Trả true nếu OK (worker set DONE), false nếu lỗi (worker set FAILED).
     */
    public boolean issueFromPool(Long orderId, BusinessBuyerInfo buyerInfo) {
        SaleInvoiceIssueService self = selfProvider.getObject();
        if (!self.tryClaim(orderId, false)) {
            log.info("[SaleIssue] Bỏ qua đơn #{} — đã phát hành/đang xử lý.", orderId);
            return true;
        }
        return self.doIssueRealFromPool(orderId, buyerInfo);
    }

    @Transactional
    public boolean doIssueRealFromPool(Long orderId, BusinessBuyerInfo buyerInfo) {
        Order order = orderRepo.findById(orderId).orElse(null);
        if (order == null) { log.error("[SaleIssue] Không tìm thấy đơn #{}", orderId); return false; }

        EInvoiceResult result;
        try {
            result = saleInvoiceService.issueInvoice(order, buyerInfo, false);
        } catch (Exception e) {
            markError(order);
            log.error("[SaleIssue] Lỗi phát hành đơn {}: {}", order.getOrderCode(), e.getMessage(), e);
            return false;
        }
        if (result == null || "ERROR".equals(result.getStatus())) {
            markError(order);
            log.error("[SaleIssue] Phát hành thất bại đơn {}: {}", order.getOrderCode(),
                    result != null ? result.getErrorMessage() : "null");
            return false;
        }

        order.setEInvoiceNo(result.getInvoiceNo());
        order.setEInvoiceIssuedDate(result.getInvoiceIssuedDate() != null
                ? result.getInvoiceIssuedDate() : System.currentTimeMillis());
        order.setEInvoiceStatus("ISSUED");
        order.setEInvoiceTemplateCode(result.getTemplateCode());
        order.setEInvoiceSeries(result.getInvoiceSeries());
        if (result.getTransactionID() != null) order.setEInvoiceTransactionId(result.getTransactionID());
        order.setUpdatedAt(System.currentTimeMillis());
        orderRepo.save(order);

        try {
            einvoiceService.sendToCqt(result.getInvoiceNo(), result.getTransactionID());
            log.info("[SaleIssue] Đã phát hành + gửi CQT đơn {} → HĐ {}",
                    order.getOrderCode(), result.getInvoiceNo());
        } catch (Exception cqt) {
            log.error("[SaleIssue] Phát hành OK nhưng gửi CQT lỗi đơn {} HĐ {}: {}",
                    order.getOrderCode(), result.getInvoiceNo(), cqt.getMessage());
        }
        // Auto gửi mail nếu khách khai báo invoiceEmail.
        try {
            invoiceMailService.sendIssuedInvoiceIfConfigured(order);
        } catch (Exception mailErr) {
            log.warn("[SaleIssue] auto-send mail HĐ {} lỗi: {}",
                    order.getEInvoiceNo(), mailErr.getMessage());
        }
        return true;
    }

    @Transactional
    public void markError(Long orderId) {
        orderRepo.findById(orderId).ifPresent(this::markError);
    }

    private void markError(Order order) {
        order.setEInvoiceStatus("ERROR");
        order.setUpdatedAt(System.currentTimeMillis());
        orderRepo.save(order);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean tryClaim(Long orderId, boolean draft) {
        List<String> blocked = draft
                ? List.of("ISSUING", "ISSUED", "DRAFT")
                : List.of("ISSUING", "ISSUED");
        return orderRepo.claimForIssue(orderId, blocked) > 0;
    }

    @Transactional
    public void doProcessIssue(Long orderId, boolean draft) {
        Order order = orderRepo.findById(orderId).orElse(null);
        if (order == null) {
            log.error("[SaleIssue] Không tìm thấy đơn #{} để phát hành", orderId);
            return;
        }

        EInvoiceResult result;
        try {
            result = saleInvoiceService.issueInvoice(order, null, draft);
        } catch (Exception e) {
            order.setEInvoiceStatus("ERROR");
            order.setUpdatedAt(System.currentTimeMillis());
            orderRepo.save(order);
            log.error("[SaleIssue] Lỗi phát hành đơn {}: {}", order.getOrderCode(), e.getMessage(), e);
            return;
        }

        if (result == null || "ERROR".equals(result.getStatus())) {
            order.setEInvoiceStatus("ERROR");
            order.setUpdatedAt(System.currentTimeMillis());
            orderRepo.save(order);
            log.error("[SaleIssue] Phát hành thất bại đơn {}: {}", order.getOrderCode(),
                    result != null ? result.getErrorMessage() : "null");
            return;
        }

        order.setEInvoiceNo(result.getInvoiceNo());
        order.setEInvoiceIssuedDate(result.getInvoiceIssuedDate() != null
                ? result.getInvoiceIssuedDate() : System.currentTimeMillis());
        order.setEInvoiceStatus(draft ? "DRAFT" : "ISSUED");
        order.setEInvoiceTemplateCode(result.getTemplateCode());
        order.setEInvoiceSeries(result.getInvoiceSeries());
        if (result.getTransactionID() != null) {
            order.setEInvoiceTransactionId(result.getTransactionID());
        }
        order.setUpdatedAt(System.currentTimeMillis());
        orderRepo.save(order);

        if (draft) {
            log.info("[SaleIssue] Đã lưu HĐ NHÁP đơn {} → {}", order.getOrderCode(), result.getInvoiceNo());
            return;
        }

        try {
            einvoiceService.sendToCqt(result.getInvoiceNo(), result.getTransactionID());
            log.info("[SaleIssue] Đã phát hành + gửi CQT đơn {} → HĐ {}",
                    order.getOrderCode(), result.getInvoiceNo());
        } catch (Exception cqt) {
            log.error("[SaleIssue] Phát hành OK nhưng gửi CQT lỗi đơn {} HĐ {}: {}",
                    order.getOrderCode(), result.getInvoiceNo(), cqt.getMessage());
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
