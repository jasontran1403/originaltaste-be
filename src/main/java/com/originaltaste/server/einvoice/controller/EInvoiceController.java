package com.originaltaste.server.einvoice.controller;

import com.originaltaste.server.dto.response.ApiResponse;
import com.originaltaste.server.einvoice.EInvoiceException;
import com.originaltaste.server.einvoice.ViettelEInvoiceConfig;
import com.originaltaste.server.einvoice.dto.EInvoiceRequestDto.*;
import com.originaltaste.server.einvoice.dto.ViettelInvoiceDto.BuyerInfo;
import com.originaltaste.server.einvoice.entity.EInvoiceStore;
import com.originaltaste.server.einvoice.repository.EInvoiceStoreRepository;
import com.originaltaste.server.einvoice.service.InvoiceMailService;
import com.originaltaste.server.einvoice.service.ViettelEInvoiceService;
import com.originaltaste.server.entity.User;
import com.originaltaste.server.entity.pos.PosOrder;
import com.originaltaste.server.entity.pos.PosOrderItem;
import com.originaltaste.server.entity.pos.PosStore;
import com.originaltaste.server.enumtype.Role;
import com.originaltaste.server.repository.OrderRepository;
import com.originaltaste.server.repository.pos.PosOrderRepository;
import com.originaltaste.server.repository.pos.PosStoreRepository;
import com.originaltaste.server.repository.pos.SellerStoreRepository;
import com.originaltaste.server.repository.pos.PosUserStoreRepository;
import com.originaltaste.server.service.PosInvoiceAutoIssueService;
import com.originaltaste.server.utils.PosOrderExportService;
import java.nio.charset.StandardCharsets;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import java.time.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/**
 * Controller xử lý tạo hóa đơn điện tử Viettel cho đơn POS.
 * Base path: /api/pos/einvoice
 *
 * Tích hợp vào flow POS:
 *   Bước 2.1 → POST /api/pos/einvoice/retail/{orderId}
 *   Bước 2.2 → POST /api/pos/einvoice/business/{orderId}
 *
 * Lấy file:  GET  /api/pos/einvoice/{invoiceNo}/pdf
 */
@RestController
@RequestMapping("/api/pos/einvoice")
@RequiredArgsConstructor
@Log4j2
public class EInvoiceController {

    private final ViettelEInvoiceService einvoiceService;
    private final PosInvoiceAutoIssueService autoIssueService;
    private final PosOrderRepository     posOrderRepo;
    private final SellerStoreRepository  sellerStoreRepository;
    private final PosUserStoreRepository posUserStoreRepository;
    private final PosStoreRepository posStoreRepository;
    private final OrderRepository orderRepository;
    private final EInvoiceStoreRepository einvoiceStoreRepository;
    private final ViettelEInvoiceConfig einvoiceConfig;
    private final InvoiceMailService invoiceMailService;
    private final PosOrderExportService posOrderExportService;
    // 2026-12-30 (Phase #3) — pool phát hành dùng chung POS + sỉ/lẻ.
    private final com.originaltaste.server.service.InvoiceIssueQueue issueQueue;
    // Phase #19 — phát hành NGAY (đồng bộ) khi bấm nút trên web.
    private final com.originaltaste.server.service.PosWebInvoiceIssueService posWebInvoiceIssueService;

    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    /**
     * 2026-12-30 (Phase #3) — GET /api/pos/einvoice/issue-pool
     * Danh sách đơn ĐANG CHỜ phát hành (pool dùng chung POS + sỉ/lẻ), sắp theo
     * thời gian phát hành dự kiến. FE load 1 lần khi mở modal, rồi nghe WS
     * /topic/einvoice/issue-pool để cập nhật realtime.
     */
    @GetMapping("/issue-pool")
    public ResponseEntity<ApiResponse<java.util.List<com.originaltaste.server.dto.InvoiceIssuePoolItem>>> issuePool() {
        return ResponseEntity.ok(ApiResponse.success(issueQueue.getPool(), "OK"));
    }

    /**
     * 2026-12-30 (Phase #4) — DELETE /api/pos/einvoice/synced-order/{orderCode}
     * Xóa 1 ĐƠN ĐÃ ĐỒNG BỘ (bản copy ở store đích) — CHỈ cho POS.
     *   - Đã phát hành hóa đơn (có eInvoiceNo) → TỪ CHỐI (409), FE báo toast.
     *   - Đang phát hành (có task PROCESSING) → TỪ CHỐI (409).
     *   - Chưa phát hành / đang chờ trong queue → xóa task PENDING khỏi pool,
     *     reset trạng thái đơn GỐC về bình thường (có thể đồng bộ lại), rồi xóa
     *     bản copy (cascade item + nguyên liệu).
     */
    @DeleteMapping("/synced-order/{orderCode}")
    @org.springframework.transaction.annotation.Transactional
    public ResponseEntity<ApiResponse<Map<String, Object>>> deleteSyncedOrder(
            @PathVariable String orderCode) {
        try {
            PosOrder order = posOrderRepo.findByOrderCode(orderCode)
                    .orElseThrow(() -> new RuntimeException("Không tìm thấy đơn " + orderCode));

            if (!Boolean.TRUE.equals(order.getIsCopied())) {
                return ResponseEntity.ok(ApiResponse.error(400,
                        "Chỉ xóa được đơn đã đồng bộ (bản copy)."));
            }
            if (order.getEInvoiceNo() != null && !order.getEInvoiceNo().isBlank()) {
                return ResponseEntity.ok(ApiResponse.error(409,
                        "Đơn đã phát hành hóa đơn " + order.getEInvoiceNo()
                                + " — không thể xóa."));
            }
            if (issueQueue.isProcessing(order.getId())) {
                return ResponseEntity.ok(ApiResponse.error(409,
                        "Đơn đang được phát hành, vui lòng thử lại sau ít phút."));
            }

            int removedFromQueue = issueQueue.cancelByOrderId(order.getId());

            // Reset đơn gốc → bỏ trạng thái QUEUED/ERROR để có thể đồng bộ lại.
            Long srcId = order.getCopySourceOrderId();
            if (srcId != null) {
                posOrderRepo.findById(srcId).ifPresent(src -> {
                    src.setEInvoiceStatus(null);
                    src.setUpdatedAt(System.currentTimeMillis());
                    posOrderRepo.save(src);
                });
            }

            Long copyId = order.getId();
            posOrderRepo.delete(order);   // cascade items + ingredients

            log.info("[EInvoice] Đã xóa đơn đồng bộ {} (copy #{}), bỏ {} task khỏi queue.",
                    orderCode, copyId, removedFromQueue);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("deleted", true);
            resp.put("orderCode", orderCode);
            resp.put("removedFromQueue", removedFromQueue);
            return ResponseEntity.ok(ApiResponse.success(resp, "Đã xóa đơn đồng bộ"));
        } catch (Exception e) {
            return handleEInvoiceError("deleteSynced", orderCode, e);
        }
    }

    /**
     * GET /api/pos/einvoice/orders
     * Params:
     *   date=2025-05-20          → lấy 1 ngày (mặc định hôm nay)
     *   fromDate=...&toDate=...  → lấy theo range
     *   page, size
     *
     * ACCOUNTANT / SUPERADMIN → lấy tất cả PosOrder, không filter store.
     * Các role khác → filter theo store của user.
     */
    @GetMapping("/orders")
    public ResponseEntity<ApiResponse<Map<String, Object>>> listOrders(
            @RequestParam(required = false) String date,
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @RequestParam(required = false) Long storeId,
            @RequestParam(defaultValue = "0")  int page,
            @RequestParam(defaultValue = "50") int size,
            Authentication auth) {
        try {
            User user = (User) auth.getPrincipal();

            // ── Tính khoảng thời gian (GMT+7) ──────────────────────
            LocalDate ldFrom, ldTo;
            if (fromDate != null && !fromDate.isBlank()
                    && toDate != null && !toDate.isBlank()) {
                ldFrom = LocalDate.parse(fromDate);
                ldTo   = LocalDate.parse(toDate);
            } else {
                ldFrom = ldTo = (date != null && !date.isBlank())
                        ? LocalDate.parse(date)
                        : LocalDate.now(VN_ZONE);
            }
            long fromTs = ldFrom.atStartOfDay(VN_ZONE).toInstant().toEpochMilli();
            long toTs   = ldTo.plusDays(1).atStartOfDay(VN_ZONE).toInstant().toEpochMilli() - 1;

            var pr = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));

            // ── Query theo role ─────────────────────────────────────
            org.springframework.data.domain.Page<PosOrder> paged;

            boolean isGlobal = user.getRole() == Role.ACCOUNTANT
                    || user.getRole() == Role.SUPERADMIN;

            if (isGlobal) {
                // ACCOUNTANT/SUPERADMIN được phép lọc theo cửa hàng bất kỳ (storeId=null → tất cả)
                paged = (storeId != null)
                        ? posOrderRepo.findByStoreIdAndTimeRange(storeId, fromTs, toTs, pr)
                        : posOrderRepo.findAllByTimeRange(fromTs, toTs, pr);
            } else {
                // Role khác luôn bị khóa vào store của chính mình, bỏ qua storeId client gửi lên
                Long ownStoreId = resolveStoreIdForSeller(user.getId());
                paged = posOrderRepo.findByStoreIdAndTimeRange(ownStoreId, fromTs, toTs, pr);
            }

            List<Map<String, Object>> rows = paged.getContent().stream()
                    .map(this::toOrderMap)
                    .toList();

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("content",       rows);
            result.put("totalElements", paged.getTotalElements());
            result.put("totalPages",    paged.getTotalPages());
            result.put("currentPage",   paged.getNumber());

            return ResponseEntity.ok(ApiResponse.success(result, "OK"));
        } catch (Exception e) {
            log.error("[EInvoice] listOrders error", e);
            return ResponseEntity.ok(ApiResponse.error(500, e.getMessage()));
        }
    }

    /**
     * GET /api/pos/einvoice/stores
     * Danh sách cửa hàng để đổ dropdown filter ở màn hình hóa đơn.
     * ACCOUNTANT/SUPERADMIN → tất cả cửa hàng đang hoạt động.
     * Role khác → chỉ cửa hàng của chính mình.
     */
    @GetMapping("/stores")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> listStores(Authentication auth) {
        try {
            User user = (User) auth.getPrincipal();
            boolean isGlobal = user.getRole() == Role.ACCOUNTANT
                    || user.getRole() == Role.SUPERADMIN;

            var stores = posStoreRepository.findAllByOrderByIdAsc().stream()
                    .filter(s -> isGlobal || s.getId().equals(resolveStoreIdForSeller(user.getId())))
                    .filter(PosStore::isActive)
                    .map(s -> {
                        Map<String, Object> m = new LinkedHashMap<String, Object>();
                        m.put("id", s.getId());
                        m.put("name", s.getName());
                        return m;
                    })
                    .toList();

            return ResponseEntity.ok(ApiResponse.success(stores, "OK"));
        } catch (Exception e) {
            log.error("[EInvoice] listStores error", e);
            return ResponseEntity.ok(ApiResponse.error(500, e.getMessage()));
        }
    }


    @GetMapping("/orders/export")
    public ResponseEntity<byte[]> exportOrders(
            @RequestParam(required = false) String date,
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @RequestParam(required = false) Long storeId,
            Authentication auth) {
        try {
            User user = (User) auth.getPrincipal();

            LocalDate ldFrom, ldTo;
            if (fromDate != null && !fromDate.isBlank()
                    && toDate != null && !toDate.isBlank()) {
                ldFrom = LocalDate.parse(fromDate);
                ldTo   = LocalDate.parse(toDate);
            } else {
                ldFrom = ldTo = (date != null && !date.isBlank())
                        ? LocalDate.parse(date)
                        : LocalDate.now(VN_ZONE);
            }
            if (ldTo.isBefore(ldFrom)) {
                LocalDate tmp = ldFrom; ldFrom = ldTo; ldTo = tmp;
            }
            long fromTs = ldFrom.atStartOfDay(VN_ZONE).toInstant().toEpochMilli();
            long toTs   = ldTo.plusDays(1).atStartOfDay(VN_ZONE).toInstant().toEpochMilli() - 1;

            boolean isGlobal = user.getRole() == Role.ACCOUNTANT
                    || user.getRole() == Role.SUPERADMIN;

            Long targetStoreId = isGlobal ? storeId : resolveStoreIdForSeller(user.getId());

            String storeName    = "Tất cả cửa hàng";
            String storeAddress = null;
            String storePhone   = null;
            if (targetStoreId != null) {
                var store = posStoreRepository.findById(targetStoreId).orElse(null);
                if (store != null) {
                    storeName    = store.getName();
                    storeAddress = store.getAddress();
                    storePhone   = store.getPhone();
                } else {
                    storeName = "Cửa hàng #" + targetStoreId;
                }
            }

            byte[] excel = posOrderExportService.exportForEOffice(
                    targetStoreId, storeName, storeAddress, storePhone, fromTs, toTs);

            String filename = "bao-cao-don-hang-pos_" + ldFrom
                    + (ldFrom.equals(ldTo) ? "" : "_" + ldTo) + ".xlsx";

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" + filename + "\"")
                    .header(HttpHeaders.CONTENT_TYPE,
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                    .body(excel);

        } catch (Exception e) {
            log.error("[EInvoice] exportOrders error", e);
            return ResponseEntity.badRequest()
                    .contentType(MediaType.TEXT_PLAIN)
                    .body(("Lỗi xuất báo cáo: " + e.getMessage()).getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * Lỗi nghiệp vụ (dải chưa tạo, hết số, sai tài khoản...) chỉ log WARN 1 dòng —
     * không đổ stack trace vì đây không phải bug, và trả message tiếng Việt cho UI.
     */
    private <T> ResponseEntity<ApiResponse<T>> handleEInvoiceError(String op, String orderCode, Exception e) {
        if (e instanceof EInvoiceException ex) {
            log.warn("[EInvoice] {} orderCode={} — {} ({})", op, orderCode, ex.getMessage(), ex.getKind());
            return ResponseEntity.ok(ApiResponse.error(400, ex.getMessage()));
        }
        log.error("[EInvoice] {} error orderCode={}", op, orderCode, e);
        return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
    }

    /**
     * Resolve EInvoiceStore từ body — ưu tiên businessLocationId (dropdown chọn
     * trên UI), không có thì null (service fallback về config mặc định).
     */
    private EInvoiceStore resolveStore(BusinessBuyerInfo body) {
        if (body != null && body.getBusinessLocationId() != null) {
            return einvoiceStoreRepository.findById(body.getBusinessLocationId())
                    .orElseThrow(() -> new RuntimeException(
                            "Không tìm thấy cửa hàng #" + body.getBusinessLocationId()));
        }

        final String fallback = einvoiceConfig.invoiceSeriesFor(true);
        List<EInvoiceStore> active =
                einvoiceStoreRepository.findAllByActiveTrueOrderByDisplayOrderAscIdAsc();

        var matched = active.stream()
                .filter(s -> fallback.equalsIgnoreCase(s.getInvoiceSeries()))
                .findFirst();
        if (matched.isPresent()) {
            log.warn("[EInvoice] FE không gửi businessLocationId — dùng dải mặc định {} (#{})",
                    fallback, matched.get().getId());
            return matched.get();
        }

        if (active.size() == 1) {
            EInvoiceStore only = active.get(0);
            log.warn("[EInvoice] FE không gửi businessLocationId, chưa khai dải mặc định {} — "
                            + "dùng dải duy nhất đang hoạt động: #{} {}",
                    fallback, only.getId(), only.getInvoiceSeries());
            return only;
        }

        log.warn("[EInvoice] FE không gửi businessLocationId và bảng einvoice_store chưa khai "
                        + "dải {} — hóa đơn sẽ phát hành bằng ký hiệu mặc định trong application.yml ({}).",
                fallback, fallback);
        return null;
    }

    /**
     * Dải hóa đơn dùng cho hóa đơn TẶNG.
     *
     * 2026-11-28: hóa đơn tặng trước đây luôn dùng ký hiệu mặc định (C26MOT)
     * trong khi hóa đơn chính đã phát hành bằng C26MOA/C26MOB. Nay ưu tiên:
     *   1. Cửa hàng FE gửi lên (businessLocationId)
     *   2. ĐÚNG dải mà hóa đơn chính của đơn này đã dùng
     *   3. resolveStore() như hóa đơn thường
     */
    private EInvoiceStore resolveGiftStore(PosOrder order, BusinessBuyerInfo body) {
        if (body != null && body.getBusinessLocationId() != null) {
            return resolveStore(body);
        }
        String mainSeries = order.getEInvoiceSeries();
        if (mainSeries != null && !mainSeries.isBlank()) {
            var matched = einvoiceStoreRepository.findAllByOrderByDisplayOrderAscIdAsc().stream()
                    .filter(s -> mainSeries.equalsIgnoreCase(s.getInvoiceSeries()))
                    .findFirst();
            if (matched.isPresent()) {
                log.info("[EInvoice][Gift] Dùng lại dải {} của hóa đơn chính {}",
                        mainSeries, order.getEInvoiceNo());
                return matched.get();
            }
        }
        return resolveStore(body);
    }

    /** SELLER / ADMIN / POS — phải có store */
    private Long resolveStoreIdForSeller(Long userId) {
        var ss = sellerStoreRepository.findBySellerId(userId);
        if (ss.isPresent()) return ss.get().getStore().getId();
        return posUserStoreRepository.findByUserId(userId)
                .map(pus -> pus.getStore().getId())
                .orElseThrow(() -> new RuntimeException("Tài khoản chưa được gán store"));
    }

    private Map<String, Object> toOrderMap(PosOrder o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id",                  o.getId());
        m.put("orderCode",           o.getOrderCode());
        m.put("appOrderCode",        o.getAppOrderCode());
        m.put("status",              o.getStatus());

        // Store info
        m.put("storeId",    o.getStore() != null ? o.getStore().getId()   : null);
        m.put("storeName",  o.getStore() != null ? o.getStore().getName() : null);

        // Khách hàng
        m.put("customerName",        o.getCustomerName());
        m.put("customerPhone",       o.getCustomerPhone());
        m.put("orderSource",         o.getOrderSource());
        m.put("paymentMethod",       o.getPaymentMethod());
        m.put("invoiceAddress", o.getInvoiceAddress());

        // Tiền
        m.put("totalAmount",         o.getTotalAmount());      // tạm tính (trước VAT, trước CK)
        m.put("totalVatAmount",      o.getTotalVatAmount());   // thuế VAT
        m.put("discountAmount",      o.getDiscountAmount());   // chiết khấu
        m.put("finalAmount",         o.getFinalAmount());      // cuối cùng

        m.put("createdAt",           o.getCreatedAt());

        // Invoice submitted info
        boolean submitted = o.getInvoiceTaxCode() != null && !o.getInvoiceTaxCode().isBlank();
        m.put("invoiceSubmitted",    submitted);
        if (submitted) {
            Map<String, Object> invoiceDetail = new LinkedHashMap<>();
            invoiceDetail.put("taxCode",     o.getInvoiceTaxCode());
            invoiceDetail.put("companyName", o.getInvoiceCompanyName());
            invoiceDetail.put("email",       o.getInvoiceEmail());
            invoiceDetail.put("submittedAt", o.getInvoiceSubmittedAt());
            invoiceDetail.put("address", o.getInvoiceAddress());
            m.put("invoiceDetail", invoiceDetail);
        }

        // EInvoice result (hóa đơn chính)
        m.put("eInvoiceNo",          o.getEInvoiceNo());
        m.put("eInvoiceStatus",      o.getEInvoiceStatus());
        m.put("eInvoicePdfUrl",      o.getEInvoicePdfUrl());
        m.put("eInvoiceIssuedDate",  o.getEInvoiceIssuedDate());

        // 2026-12-29 — Trạng thái CQT (Cơ quan Thuế).
        m.put("cqtStatus",    o.getCqtStatus());
        m.put("cqtCode",      o.getCqtCode());
        m.put("cqtCheckedAt", o.getCqtCheckedAt());

        // Hóa đơn TẶNG (chỉ có khi đơn có item giảm 100% về 0)
        boolean hasGift = ViettelEInvoiceService.hasGiftItems(o);
        m.put("hasGiftItems",            hasGift);
        m.put("giftEInvoiceNo",          o.getGiftEInvoiceNo());
        m.put("giftEInvoiceStatus",      o.getGiftEInvoiceStatus());
        m.put("giftEInvoiceIssuedDate",  o.getGiftEInvoiceIssuedDate());
        m.put("giftEInvoiceSeries",      o.getGiftEInvoiceSeries());
        m.put("giftEInvoiceTemplateCode", o.getGiftEInvoiceTemplateCode());

        // Deadline check (12h GMT+7)
        boolean expired = o.getCreatedAt() != null
                && (System.currentTimeMillis() - o.getCreatedAt()) > 12L * 3600_000L;
        m.put("invoiceDeadlineExpired", expired);

        java.util.List<Map<String, Object>> items = new java.util.ArrayList<>();
        if (o.getItems() != null) {
            for (var it : o.getItems()) {
                Map<String, Object> im = new LinkedHashMap<>();
                im.put("productName",   it.getProductName());
                im.put("quantity",      it.getQuantity());
                im.put("finalUnitPrice", it.getFinalUnitPrice());
                im.put("vatPercent",    it.getVatPercent());
                im.put("vatAmount",     it.getVatAmount());
                im.put("subtotal",      it.getSubtotal());
                im.put("addonAmount",   it.getAddonAmount());
                im.put("note",          it.getNote());
                im.put("looseSale",     it.getLooseSale());
                im.put("looseQuantity", it.getLooseQuantity());
                im.put("looseUnit",     it.getLooseUnit());
                items.add(im);
            }
        }
        m.put("items", items);

        return m;
    }

    @PostMapping("/orders/{orderId}/send-mail")
    public ResponseEntity<ApiResponse<String>> sendInvoiceMail(
            @PathVariable Long orderId,
            @RequestBody(required = false) Map<String, String> body) {
        try {
            PosOrder order = posOrderRepo.findById(orderId)
                    .orElseThrow(() -> new RuntimeException("Không tìm thấy đơn #" + orderId));

            String email = body != null ? body.get("email") : null;
            if (email != null && !email.isBlank()) {
                order.setInvoiceEmail(email.trim());
                posOrderRepo.save(order);
            } else {
                email = order.getInvoiceEmail();
            }

            // 2026-12-25: gửi mail đổi sang ASYNC — pre-check xong, trả về NGAY.
            // Quá trình fetch PDF từ Viettel + SMTP send chạy ở thread pool
            // (xem InvoiceMailService). Lỗi gửi mail chỉ log, xử lý sau.
            invoiceMailService.sendIssuedInvoice(order, email);
            return ResponseEntity.ok(ApiResponse.success(
                    "Hệ thống đã lên lịch gửi hóa đơn tới " + email, "SCHEDULED"));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(400, e.getMessage()));
        }
    }

    /**
     * Lưu kết quả hóa đơn vào PosOrder sau khi tạo thành công.
     */
    private void saveInvoiceResult(PosOrder order, EInvoiceResult result, String status) {
        try {
            order.setEInvoiceNo(result.getInvoiceNo());
            order.setEInvoiceIssuedDate(result.getInvoiceIssuedDate());
            order.setEInvoiceStatus(status);
            // Lưu mẫu số/ký hiệu thực tế — cần khi lấy file PDF/XML về sau
            order.setEInvoiceTemplateCode(result.getTemplateCode());
            order.setEInvoiceSeries(result.getInvoiceSeries());
            // Lưu transactionID để dùng khi gửi CQT
            if (result.getTransactionID() != null) {
                order.setEInvoiceTransactionId(result.getTransactionID());
            }
            posOrderRepo.save(order);
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(EInvoiceController.class)
                    .error("[EInvoice] Không lưu được kết quả vào PosOrder #{}: {}", order.getId(), e.getMessage());
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // Bước 2.1: Khách lẻ KHÔNG lấy hóa đơn
    // ─────────────────────────────────────────────────────────────────

    /**
     * POST /api/pos/einvoice/retail/{orderId}
     *
     * Tạo hóa đơn điện tử cho khách lẻ (buyerNotGetInvoice=1).
     * Không cần body — chỉ cần orderId.
     */
    @PostMapping("/retail/{orderCode}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createRetailInvoice(
            @PathVariable String orderCode,
            @RequestBody(required = false) BusinessBuyerInfo storeCtx,
            Authentication auth) {
        try {
            PosOrder order = findOrder(orderCode, auth);
            if (order.getEInvoiceNo() != null && !order.getEInvoiceNo().isBlank()) {
                return ResponseEntity.ok(ApiResponse.error(400,
                        "Đơn đã có hóa đơn: " + order.getEInvoiceNo()));
            }
            if ("ISSUING".equals(order.getEInvoiceStatus())) {
                return ResponseEntity.ok(ApiResponse.error(409,
                        "Đơn " + orderCode + " đang được phát hành, vui lòng thử lại sau."));
            }
            // Phase #19 — Bấm phát hành trên web = PHÁT HÀNH NGAY (đồng bộ).
            // Nếu đơn đang nằm trong hàng đợi (vd POS đồng bộ chờ 15') → gỡ khỏi
            // queue trước để KHÔNG bị phát hành lần 2; đồng thời WS "removed" để
            // pool trên UI cập nhật tức thì.
            int removedFromQueue = issueQueue.cancelByOrderId(order.getId());
            boolean ok = posWebInvoiceIssueService.issueRetail(order.getId(), storeCtx);
            PosOrder issued = posOrderRepo.findById(order.getId()).orElse(order);
            if (!ok || issued.getEInvoiceNo() == null || issued.getEInvoiceNo().isBlank()) {
                return ResponseEntity.ok(ApiResponse.error(400,
                        "Phát hành hóa đơn thất bại, vui lòng thử lại."));
            }
            log.info("[EInvoice] Retail issued NOW: orderCode={} → HĐ {} (gỡ {} task khỏi queue)",
                    orderCode, issued.getEInvoiceNo(), removedFromQueue);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("issued", true);
            resp.put("orderCode", orderCode);
            resp.put("status", "ISSUED");
            resp.put("invoiceNo", issued.getEInvoiceNo());
            return ResponseEntity.ok(ApiResponse.success(resp,
                    "Đã phát hành hóa đơn " + issued.getEInvoiceNo()));

        } catch (Exception e) {
            return handleEInvoiceError("retail", orderCode, e);
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // Bước 2.2: Khách CÓ MST
    // ─────────────────────────────────────────────────────────────────

    /**
     * POST /api/pos/einvoice/business/{orderId}
     *
     * Body:
     * {
     *   "taxCode":     "0100109106-999",
     *   "companyName": "Công ty TNHH ABC",
     *   "address":     "123 Nguyễn Huệ, Q1, TP.HCM",
     *   "email":       "ketoan@abc.vn",
     *   "phone":       "0901234567"
     * }
     */
    @PostMapping("/business/{orderCode}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createBusinessInvoice(
            @PathVariable String orderCode,
            @RequestBody BusinessBuyerInfo buyerInfo,
            Authentication auth) {
        try {
            if (buyerInfo.getTaxCode() == null || buyerInfo.getTaxCode().isBlank()) {
                return ResponseEntity.ok(ApiResponse.error(400, "Thiếu mã số thuế người mua"));
            }
            if (buyerInfo.getCompanyName() == null || buyerInfo.getCompanyName().isBlank()) {
                return ResponseEntity.ok(ApiResponse.error(400, "Thiếu tên công ty người mua"));
            }

            PosOrder order = findOrder(orderCode, auth);
            if (order.getEInvoiceNo() != null && !order.getEInvoiceNo().isBlank()) {
                return ResponseEntity.ok(ApiResponse.error(400,
                        "Đơn đã có hóa đơn: " + order.getEInvoiceNo()));
            }
            if ("ISSUING".equals(order.getEInvoiceStatus())) {
                return ResponseEntity.ok(ApiResponse.error(409,
                        "Đơn " + orderCode + " đang được phát hành, vui lòng thử lại sau."));
            }
            // Phase #19 — Phát hành NGAY (đồng bộ) + gỡ khỏi queue nếu đang chờ.
            int removedFromQueue = issueQueue.cancelByOrderId(order.getId());
            boolean ok = posWebInvoiceIssueService.issueBusiness(order.getId(), buyerInfo);
            PosOrder issued = posOrderRepo.findById(order.getId()).orElse(order);
            if (!ok || issued.getEInvoiceNo() == null || issued.getEInvoiceNo().isBlank()) {
                return ResponseEntity.ok(ApiResponse.error(400,
                        "Phát hành hóa đơn thất bại, vui lòng thử lại."));
            }
            log.info("[EInvoice] Business issued NOW: orderCode={}, taxCode={} → HĐ {} (gỡ {} task khỏi queue)",
                    orderCode, buyerInfo.getTaxCode(), issued.getEInvoiceNo(), removedFromQueue);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("issued", true);
            resp.put("orderCode", orderCode);
            resp.put("status", "ISSUED");
            resp.put("invoiceNo", issued.getEInvoiceNo());
            return ResponseEntity.ok(ApiResponse.success(resp,
                    "Đã phát hành hóa đơn " + issued.getEInvoiceNo()));

        } catch (Exception e) {
            return handleEInvoiceError("business", orderCode, e);
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // Tạo hóa đơn nháp (preview)
    // ─────────────────────────────────────────────────────────────────

    /**
     * POST /api/pos/einvoice/draft/{orderId}
     *
     * Tạo nháp để nhân viên xem trước. Body giống /business hoặc để trống cho retail.
     * Dùng endpoint createOrUpdateInvoiceDraft.
     */
    @PostMapping("/draft/{orderCode}")
    public ResponseEntity<ApiResponse<EInvoiceResult>> createDraftInvoice(
            @PathVariable String orderCode,
            @RequestBody(required = false) BusinessBuyerInfo buyerInfo,
            Authentication auth) {
        try {
            PosOrder order = findOrder(orderCode, auth);

            BuyerInfo buyer;
            if (buyerInfo != null && buyerInfo.getTaxCode() != null) {
                // Có MST
                buyer = BuyerInfo.builder()
                        .buyerLegalName(buyerInfo.getCompanyName())
                        .buyerTaxCode(buyerInfo.getTaxCode())
                        .buyerAddressLine(buyerInfo.getAddress())
                        .buyerEmail(buyerInfo.getEmail())
                        .buyerPhoneNumber(buyerInfo.getPhone())
                        .buyerNotGetInvoice("0")
                        .build();
            } else {
                // Khách lẻ
                buyer = BuyerInfo.builder()
                        .buyerName("Bán cho người tiêu dùng")
                        .buyerNotGetInvoice("1")
                        .build();
            }

            EInvoiceStore store = resolveStore(buyerInfo);
            EInvoiceResult result = einvoiceService.createDraftInvoice(order, buyer, store);
            return ResponseEntity.ok(ApiResponse.success(result, "Tạo hóa đơn nháp thành công"));

        } catch (Exception e) {
            return handleEInvoiceError("draft", orderCode, e);
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // Lấy file hóa đơn
    // ─────────────────────────────────────────────────────────────────

    /**
     * GET /api/pos/einvoice/{invoiceNo}/pdf
     *
     * Trả về file PDF hóa đơn để download thẳng từ browser / POS app.
     * VD: GET /api/pos/einvoice/K24TXM5/pdf
     */
    @GetMapping("/{invoiceNo}/pdf")
    public ResponseEntity<byte[]> getInvoicePdf(@PathVariable String invoiceNo) {
        try {
            String base64 = einvoiceService.getInvoicePdfBase64(invoiceNo, resolveTemplateCode(invoiceNo));
            if (base64 == null) {
                return ResponseEntity.notFound().build();
            }
            byte[] pdfBytes = einvoiceService.decodePdfBytes(base64);

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"invoice-" + invoiceNo + ".pdf\"")
                    .contentType(MediaType.APPLICATION_PDF)
                    .contentLength(pdfBytes.length)
                    .body(pdfBytes);

        } catch (EInvoiceException e) {
            log.warn("[EInvoice] getInvoicePdf invoiceNo={} — {}", invoiceNo, e.getMessage());
            return ResponseEntity.status(502).build();
        } catch (Exception e) {
            log.error("[EInvoice] getInvoicePdf error invoiceNo={}", invoiceNo, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * GET /api/pos/einvoice/{invoiceNo}/pdf-base64
     *
     * Trả về Base64 PDF (dùng cho POS app mobile muốn render inline).
     */
    @GetMapping("/{invoiceNo}/pdf-base64")
    public ResponseEntity<ApiResponse<String>> getInvoicePdfBase64(@PathVariable String invoiceNo) {
        try {
            String base64 = einvoiceService.getInvoicePdfBase64(invoiceNo, resolveTemplateCode(invoiceNo));
            return ResponseEntity.ok(ApiResponse.success(base64, "OK"));
        } catch (Exception e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    /**
     * GET /api/pos/einvoice/{invoiceNo}/xml
     *
     * Trả về file XML (dữ liệu gốc hóa đơn điện tử).
     */
    @GetMapping("/{invoiceNo}/xml")
    public ResponseEntity<byte[]> getInvoiceXml(@PathVariable String invoiceNo) {
        try {
            String base64 = einvoiceService.getInvoiceXmlBase64(invoiceNo, resolveTemplateCode(invoiceNo));
            byte[] xmlBytes = einvoiceService.decodePdfBytes(base64); // same decode logic

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"invoice-" + invoiceNo + ".xml\"")
                    .contentType(MediaType.APPLICATION_XML)
                    .body(xmlBytes);

        } catch (EInvoiceException e) {
            log.warn("[EInvoice] getInvoiceXml invoiceNo={} — {}", invoiceNo, e.getMessage());
            return ResponseEntity.status(502).build();
        } catch (Exception e) {
            log.error("[EInvoice] getInvoiceXml error invoiceNo={}", invoiceNo, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // Xem trước PDF hóa đơn (không phát hành)
    // ─────────────────────────────────────────────────────────────────

    /**
     * POST /api/pos/einvoice/preview/{orderCode}
     * Tạo PDF xem trước hóa đơn nháp (createInvoiceDraftPreview).
     * Không có giá trị pháp lý, không lưu DB.
     * Body (optional): BusinessBuyerInfo nếu là HĐ doanh nghiệp
     */
    @PostMapping("/preview/{orderCode}")
    public ResponseEntity<ApiResponse<String>> previewInvoice(
            @PathVariable String orderCode,
            @RequestBody(required = false) BusinessBuyerInfo buyerInfo,
            Authentication auth) {
        try {
            PosOrder order = findOrder(orderCode, auth);
            BuyerInfo buyer;
            // Phase #34.2 — resolve taxCode theo thứ tự ưu tiên:
            //   1. buyerInfo từ body (admin eInvoice nhập trực tiếp lúc preview)
            //   2. order.invoiceTaxCode lưu trong DB (được populate từ customer
            //      lúc tạo đơn / sync — Phase #34)
            //   3. Không có cả 2 → preview khách lẻ.
            String effectiveTaxCode = (buyerInfo != null && buyerInfo.getTaxCode() != null
                    && !buyerInfo.getTaxCode().isBlank())
                    ? buyerInfo.getTaxCode().trim()
                    : (order.getInvoiceTaxCode() != null && !order.getInvoiceTaxCode().isBlank()
                    ? order.getInvoiceTaxCode().trim()
                    : null);

            if (effectiveTaxCode != null) {
                // Lấy các field khác từ buyerInfo > order DB
                String effCompany = (buyerInfo != null && buyerInfo.getCompanyName() != null
                        && !buyerInfo.getCompanyName().isBlank())
                        ? buyerInfo.getCompanyName() : order.getInvoiceCompanyName();
                String effAddress = (buyerInfo != null && buyerInfo.getAddress() != null
                        && !buyerInfo.getAddress().isBlank())
                        ? buyerInfo.getAddress() : order.getInvoiceAddress();
                String effEmail   = (buyerInfo != null && buyerInfo.getEmail() != null)
                        ? buyerInfo.getEmail() : order.getInvoiceEmail();
                String effPhone   = (buyerInfo != null) ? buyerInfo.getPhone() : null;
                // Phase #34.2 — buyerName (Tên khách mua) lấy từ customer_name
                // của đơn, khác buyerLegalName (= company). Null → để trống.
                String effBuyerName = (order.getCustomerName() != null
                        && !order.getCustomerName().isBlank())
                        ? order.getCustomerName().trim() : null;

                buyer = BuyerInfo.builder()
                        .buyerName(effBuyerName)       // Phase #34.2
                        .buyerLegalName(effCompany)
                        .buyerTaxCode(effectiveTaxCode)
                        .buyerAddressLine(effAddress)
                        .buyerEmail(effEmail)
                        .buyerPhoneNumber(effPhone)
                        .buyerNotGetInvoice("0")
                        .build();
            } else {
                buyer = BuyerInfo.builder()
                        .buyerName("Bán cho người tiêu dùng")
                        .buyerNotGetInvoice("1")
                        .build();
            }
            EInvoiceStore store = resolveStore(buyerInfo);
            boolean includeVariantNote = buyerInfo == null
                    || buyerInfo.getIncludeVariantNote() == null
                    || buyerInfo.getIncludeVariantNote();
            String pdfBase64 = einvoiceService.previewInvoice(order, buyer, store, includeVariantNote);
            return ResponseEntity.ok(ApiResponse.success(pdfBase64, "OK"));
        } catch (Exception e) {
            return handleEInvoiceError("preview", orderCode, e);
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // Gửi hóa đơn lên cơ quan thuế (CQT)
    // ─────────────────────────────────────────────────────────────────

    /**
     * POST /api/pos/einvoice/{orderCode}/send-cqt
     * Gửi hóa đơn đã phát hành lên CQT.
     * Cần order đã có eInvoiceNo và transactionID.
     */
    @PostMapping("/{orderCode}/send-cqt")
    public ResponseEntity<ApiResponse<Map<String, Object>>> sendToCqt(
            @PathVariable String orderCode,
            Authentication auth) {
        try {
            PosOrder order = findOrder(orderCode, auth);
            if (order.getEInvoiceNo() == null || order.getEInvoiceNo().isBlank()) {
                return ResponseEntity.ok(ApiResponse.error(400, "Đơn hàng chưa có hóa đơn được phát hành"));
            }
            Map<String, Object> result = einvoiceService.sendToCqt(
                    order.getEInvoiceNo(),
                    order.getEInvoiceTransactionId()
            );
            return ResponseEntity.ok(ApiResponse.success(result, "Gửi CQT thành công"));
        } catch (Exception e) {
            return handleEInvoiceError("sendToCqt", orderCode, e);
        }
    }

    /**
     * 2026-12-29 — Kiểm tra CQT đã chấp nhận hóa đơn hay chưa. Query Viettel
     * bằng transactionUuid và trả trạng thái:
     *   - ACCEPTED: CQT đã chấp nhận (có codeOfTax hoặc status "Đã cấp mã")
     *   - PENDING:  đang chờ CQT xử lý
     *   - REJECTED: CQT từ chối
     *   - UNKNOWN:  Viettel không trả status rõ ràng
     *
     * Cache kết quả vào PosOrder.cqtStatus / cqtCode / cqtCheckedAt để lần
     * sau FE đọc ngay không cần query Viettel.
     */
    @GetMapping("/{orderCode}/cqt-status")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getCqtStatus(
            @PathVariable String orderCode,
            Authentication auth) {
        try {
            PosOrder order = findOrder(orderCode, auth);
            if (order.getEInvoiceNo() == null || order.getEInvoiceNo().isBlank()) {
                return ResponseEntity.ok(ApiResponse.error(400,
                        "Đơn hàng chưa có hóa đơn được phát hành"));
            }
            Map<String, Object> status = einvoiceService.getInvoiceCqtStatus(
                    order.getEInvoiceNo(), order.getEInvoiceTransactionId());
            String s = (String) status.get("cqtStatus");
            String code = (String) status.get("cqtCode");
            if (s != null && !"UNKNOWN".equals(s)) {
                order.setCqtStatus(s);
                if (code != null) order.setCqtCode(code);
                order.setCqtCheckedAt(System.currentTimeMillis());
                posOrderRepo.save(order);
            }
            return ResponseEntity.ok(ApiResponse.success(status, "OK"));
        } catch (Exception e) {
            return handleEInvoiceError("cqtStatus", orderCode, e);
        }
    }

    // ─────────────────────────────────────────────────────────────────
    // Helper
    // ─────────────────────────────────────────────────────────────────

    /**
     * Hệ thống dùng 2 dải hóa đơn (POS máy tính tiền / bán sỉ/lẻ) nên phải tra ngược
     * mẫu số của chính hóa đơn đó trước khi xin file từ Viettel.
     * Không tìm thấy (hóa đơn cũ, phát hành trước khi có cột này) → null, service
     * sẽ fallback về mẫu số mặc định.
     */
    private String resolveTemplateCode(String invoiceNo) {
        // 2026-12-18: Dùng bản List — một số số hóa đơn bị trùng ở >1 đơn (dữ liệu cũ /
        //   phát hành lại) khiến findByEInvoiceNo(getSingleResult) ném NonUniqueResult.
        for (var o : posOrderRepo.findAllByEInvoiceNo(invoiceNo)) {
            if (o.getEInvoiceTemplateCode() != null) return o.getEInvoiceTemplateCode();
        }
        // Có thể là hóa đơn TẶNG — tra theo gift_einvoice_no
        for (var o : posOrderRepo.findAllByGiftEInvoiceNo(invoiceNo)) {
            if (o.getGiftEInvoiceTemplateCode() != null) return o.getGiftEInvoiceTemplateCode();
        }
        for (var o : orderRepository.findAllByEInvoiceNo(invoiceNo)) {
            if (o.getEInvoiceTemplateCode() != null) return o.getEInvoiceTemplateCode();
        }
        return null;
    }

    /**
     * Phase #46 / #47 — Load order eager:
     *   #46 JOIN FETCH items (fix lazy order.items)
     *   #47 force-init items[].selectedIngredients khi session OSIV còn alive
     *       (trước khi autoIssueService.tryClaim mở REQUIRES_NEW txn có thể
     *        evict entity khỏi L1 cache, gây LazyInit khi service build HĐ
     *        gọi poi.getSelectedIngredients() ở resolver weight-based).
     * 2 collection List→List không thể JOIN FETCH cùng query (MultipleBagFetch),
     * nên dùng Hibernate.initialize() cho nested.
     */
    private PosOrder findOrder(String orderCode, Authentication auth) {
        PosOrder order = posOrderRepo.findByOrderCodeWithItems(orderCode)
                .or(() -> posOrderRepo.findByAppOrderCodeWithItems(orderCode))
                .orElseThrow(() -> new RuntimeException("Không tìm thấy đơn hàng: " + orderCode));
        // Phase #47 — Force init nested lazy collection (selectedIngredients)
        // cho từng item, trong khi OSIV session còn mở. Sau call này, mỗi
        // PosOrderItem.selectedIngredients đã là list "cứng", không còn proxy.
        if (order.getItems() != null) {
            for (PosOrderItem it : order.getItems()) {
                org.hibernate.Hibernate.initialize(it.getSelectedIngredients());
            }
        }
        return order;
    }

    // ═══════════════════════════════════════════════════════════════════
    // HÓA ĐƠN TẶNG (gift invoice)
    // ═══════════════════════════════════════════════════════════════════
    //
    // Flow:
    //   1. Admin phát hành hóa đơn CHÍNH trước (/retail/{code} hoặc /business/{code})
    //      → order.eInvoiceNo được set.
    //   2. Admin bấm "Xem trước HĐ tặng" → POST /gift/preview/{orderCode}
    //      → trả PDF base64 (có thể xem trước cả khi chưa phát hành HĐ chính;
    //        khi đó dòng ghi chú chỉ ghi "Hàng tặng kèm, không thu" — không có mã).
    //   3. Admin bấm "Phát hành HĐ tặng" → POST /gift/issue/{orderCode}
    //      → chỉ cho phát hành khi HĐ chính đã có eInvoiceNo.
    //   4. Admin bấm "Gửi CQT HĐ tặng" → POST /gift/{orderCode}/send-cqt.
    // ═══════════════════════════════════════════════════════════════════

    /** Xem trước PDF hóa đơn tặng. Body optional: BusinessBuyerInfo (giống /preview). */
    @PostMapping("/gift/preview/{orderCode}")
    public ResponseEntity<ApiResponse<String>> previewGiftInvoice(
            @PathVariable String orderCode,
            @RequestBody(required = false) BusinessBuyerInfo buyerInfo,
            Authentication auth) {
        try {
            PosOrder order = findOrder(orderCode, auth);
            if (!ViettelEInvoiceService.hasGiftItems(order)) {
                return ResponseEntity.ok(ApiResponse.error(400,
                        "Đơn này không có sản phẩm giảm 100% nên không có hóa đơn tặng."));
            }

            BuyerInfo buyer = buildGiftBuyer(order, buyerInfo);
            String mainInvoiceRef = order.getEInvoiceNo();   // null nếu HĐ chính chưa phát hành
            EInvoiceStore giftStore = resolveGiftStore(order, buyerInfo);

            String pdfBase64 = einvoiceService.previewGiftInvoice(
                    order, buyer, mainInvoiceRef, giftStore);
            return ResponseEntity.ok(ApiResponse.success(pdfBase64, "OK"));
        } catch (Exception e) {
            return handleEInvoiceError("gift-preview", orderCode, e);
        }
    }

    /** Phát hành hóa đơn tặng (chỉ sau khi HĐ chính đã có eInvoiceNo). */
    @PostMapping("/gift/issue/{orderCode}")
    public ResponseEntity<ApiResponse<EInvoiceResult>> issueGiftInvoice(
            @PathVariable String orderCode,
            @RequestBody(required = false) BusinessBuyerInfo buyerInfo,
            Authentication auth) {
        try {
            PosOrder order = findOrder(orderCode, auth);
            if (!ViettelEInvoiceService.hasGiftItems(order)) {
                return ResponseEntity.ok(ApiResponse.error(400,
                        "Đơn này không có sản phẩm giảm 100% nên không có hóa đơn tặng."));
            }
            if (order.getEInvoiceNo() == null || order.getEInvoiceNo().isBlank()) {
                return ResponseEntity.ok(ApiResponse.error(400,
                        "Phải phát hành hóa đơn chính trước, sau đó mới phát hành hóa đơn tặng."));
            }
            if (order.getGiftEInvoiceNo() != null && !order.getGiftEInvoiceNo().isBlank()) {
                return ResponseEntity.ok(ApiResponse.error(400,
                        "Hóa đơn tặng đã phát hành trước đó: " + order.getGiftEInvoiceNo()));
            }

            BuyerInfo buyer = buildGiftBuyer(order, buyerInfo);
            EInvoiceStore giftStore = resolveGiftStore(order, buyerInfo);
            EInvoiceResult result = einvoiceService.issueGiftInvoice(
                    order, buyer, order.getEInvoiceNo(), giftStore);

            if ("ERROR".equals(result.getStatus())) {
                return ResponseEntity.ok(ApiResponse.error(400,
                        "Phát hành HĐ tặng thất bại: " + result.getErrorMessage()));
            }

            saveGiftInvoiceResult(order, result);
            log.info("[EInvoice][Gift] Issued: orderCode={} giftInvoiceNo={} mainInvoiceNo={}",
                    orderCode, result.getInvoiceNo(), order.getEInvoiceNo());
            return ResponseEntity.ok(ApiResponse.success(result, "Phát hành HĐ tặng thành công"));
        } catch (Exception e) {
            return handleEInvoiceError("gift-issue", orderCode, e);
        }
    }

    /** Gửi hóa đơn tặng lên CQT. */
    @PostMapping("/gift/{orderCode}/send-cqt")
    public ResponseEntity<ApiResponse<Map<String, Object>>> sendGiftToCqt(
            @PathVariable String orderCode,
            Authentication auth) {
        try {
            PosOrder order = findOrder(orderCode, auth);
            if (order.getGiftEInvoiceNo() == null || order.getGiftEInvoiceNo().isBlank()) {
                return ResponseEntity.ok(ApiResponse.error(400,
                        "Hóa đơn tặng chưa được phát hành."));
            }
            Map<String, Object> result = einvoiceService.sendToCqt(
                    order.getGiftEInvoiceNo(),
                    order.getGiftEInvoiceTransactionId());
            return ResponseEntity.ok(ApiResponse.success(result, "Gửi CQT HĐ tặng thành công"));
        } catch (Exception e) {
            return handleEInvoiceError("gift-sendCqt", orderCode, e);
        }
    }

    /** Buyer cho hóa đơn tặng: ưu tiên MST client gửi, không thì dùng info đã lưu trên order,
     *  cuối cùng fallback "Khách lẻ". */
    private BuyerInfo buildGiftBuyer(PosOrder order, BusinessBuyerInfo buyerInfo) {
        if (buyerInfo != null && buyerInfo.getTaxCode() != null && !buyerInfo.getTaxCode().isBlank()) {
            return BuyerInfo.builder()
                    .buyerLegalName(buyerInfo.getCompanyName())
                    .buyerTaxCode(buyerInfo.getTaxCode())
                    .buyerAddressLine(buyerInfo.getAddress() != null && !buyerInfo.getAddress().isBlank()
                            ? buyerInfo.getAddress() : order.getInvoiceAddress())
                    .buyerEmail(buyerInfo.getEmail())
                    .buyerPhoneNumber(buyerInfo.getPhone())
                    .buyerNotGetInvoice("0")
                    .build();
        }
        // Dùng thông tin KH đã submit trên order (nếu có MST)
        if (order.getInvoiceTaxCode() != null && !order.getInvoiceTaxCode().isBlank()) {
            return BuyerInfo.builder()
                    .buyerLegalName(order.getInvoiceCompanyName())
                    .buyerTaxCode(order.getInvoiceTaxCode())
                    .buyerAddressLine(order.getInvoiceAddress())
                    .buyerEmail(order.getInvoiceEmail())
                    .buyerPhoneNumber(order.getCustomerPhone())
                    .buyerNotGetInvoice("0")
                    .build();
        }
        return BuyerInfo.builder()
                .buyerName("Bán cho người tiêu dùng")
                .buyerNotGetInvoice("1")
                .build();
    }

    private void saveGiftInvoiceResult(PosOrder order, EInvoiceResult result) {
        try {
            order.setGiftEInvoiceNo(result.getInvoiceNo());
            order.setGiftEInvoiceIssuedDate(result.getInvoiceIssuedDate());
            order.setGiftEInvoiceStatus("ISSUED");
            order.setGiftEInvoiceTemplateCode(result.getTemplateCode());
            order.setGiftEInvoiceSeries(result.getInvoiceSeries());
            if (result.getTransactionID() != null) {
                order.setGiftEInvoiceTransactionId(result.getTransactionID());
            }
            posOrderRepo.save(order);
        } catch (Exception e) {
            log.error("[EInvoice][Gift] Không lưu được kết quả vào PosOrder #{}: {}",
                    order.getId(), e.getMessage());
        }
    }
}