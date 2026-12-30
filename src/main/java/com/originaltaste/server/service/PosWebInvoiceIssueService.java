package com.originaltaste.server.service;

import com.originaltaste.server.einvoice.ViettelEInvoiceConfig;
import com.originaltaste.server.einvoice.dto.EInvoiceRequestDto.BusinessBuyerInfo;
import com.originaltaste.server.einvoice.dto.EInvoiceRequestDto.EInvoiceResult;
import com.originaltaste.server.einvoice.entity.EInvoiceStore;
import com.originaltaste.server.einvoice.repository.EInvoiceStoreRepository;
import com.originaltaste.server.einvoice.service.InvoiceMailService;
import com.originaltaste.server.einvoice.service.ViettelEInvoiceService;
import com.originaltaste.server.entity.pos.PosOrder;
import com.originaltaste.server.repository.pos.PosOrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 2026-12-30 (Phase #3) — Phát hành hóa đơn POS từ WEB (khách lẻ / doanh
 * nghiệp) khi job được worker của pool nhấc ra. Tách khỏi EInvoiceController để
 * cả controller (lúc enqueue chỉ cần validate) và worker (lúc phát hành thật)
 * dùng chung logic.
 *
 * Phát hành xong TỰ gửi CQT + auto-mail (nếu khách khai báo email) — khớp với
 * yêu cầu "phát hành là tự động gửi CQT rồi", nên UI web bỏ nút gửi CQT.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PosWebInvoiceIssueService {

    private final PosOrderRepository posOrderRepo;
    private final ViettelEInvoiceService einvoiceService;
    private final EInvoiceStoreRepository einvoiceStoreRepository;
    private final ViettelEInvoiceConfig einvoiceConfig;
    private final InvoiceMailService invoiceMailService;
    private final PosInvoiceAutoIssueService autoIssueService;

    /** POS_RETAIL — khách lẻ. */
    public boolean issueRetail(Long orderId, BusinessBuyerInfo storeCtx) {
        PosOrder order = posOrderRepo.findById(orderId).orElse(null);
        if (order == null) { log.error("[WebIssue] Không tìm thấy PosOrder #{}", orderId); return false; }
        if (!autoIssueService.tryClaim(order.getId())) {
            log.info("[WebIssue] Bỏ qua đơn #{} — đã phát hành/đang xử lý.", orderId);
            return true;
        }
        boolean includeVariantNote = storeCtx == null
                || storeCtx.getIncludeVariantNote() == null
                || storeCtx.getIncludeVariantNote();
        try {
            EInvoiceStore store = resolveStore(storeCtx);
            EInvoiceResult result = einvoiceService.createRetailInvoice(order, store, includeVariantNote);
            return finish(order, result, "retail");
        } catch (Exception e) {
            autoIssueService.releaseClaim(order.getId());
            markError(order);
            log.error("[WebIssue] retail đơn {} lỗi: {}", order.getOrderCode(), e.getMessage(), e);
            return false;
        }
    }

    /** POS_BUSINESS — khách có MST. */
    public boolean issueBusiness(Long orderId, BusinessBuyerInfo buyerInfo) {
        PosOrder order = posOrderRepo.findById(orderId).orElse(null);
        if (order == null) { log.error("[WebIssue] Không tìm thấy PosOrder #{}", orderId); return false; }
        if (buyerInfo == null || buyerInfo.getTaxCode() == null || buyerInfo.getTaxCode().isBlank()) {
            log.error("[WebIssue] business đơn #{} thiếu MST — bỏ qua", orderId);
            markError(order);
            return false;
        }
        if (!autoIssueService.tryClaim(order.getId())) {
            log.info("[WebIssue] Bỏ qua đơn #{} — đã phát hành/đang xử lý.", orderId);
            return true;
        }
        boolean includeVariantNote = buyerInfo.getIncludeVariantNote() == null
                || buyerInfo.getIncludeVariantNote();
        try {
            EInvoiceStore store = resolveStore(buyerInfo);
            EInvoiceResult result = einvoiceService.createBusinessInvoice(order, buyerInfo, store, includeVariantNote);
            return finish(order, result, "business");
        } catch (Exception e) {
            autoIssueService.releaseClaim(order.getId());
            markError(order);
            log.error("[WebIssue] business đơn {} lỗi: {}", order.getOrderCode(), e.getMessage(), e);
            return false;
        }
    }

    private boolean finish(PosOrder order, EInvoiceResult result, String tag) {
        if (result == null || "ERROR".equals(result.getStatus())) {
            autoIssueService.releaseClaim(order.getId());
            markError(order);
            log.error("[WebIssue] {} đơn {} thất bại: {}", tag, order.getOrderCode(),
                    result != null ? result.getErrorMessage() : "null");
            return false;
        }
        order.setEInvoiceNo(result.getInvoiceNo());
        order.setEInvoiceIssuedDate(result.getInvoiceIssuedDate());
        order.setEInvoiceStatus("ISSUED");
        order.setEInvoiceTemplateCode(result.getTemplateCode());
        order.setEInvoiceSeries(result.getInvoiceSeries());
        if (result.getTransactionID() != null) order.setEInvoiceTransactionId(result.getTransactionID());
        order.setUpdatedAt(System.currentTimeMillis());
        posOrderRepo.save(order);
        log.info("[WebIssue] {} đơn {} → HĐ {}", tag, order.getOrderCode(), result.getInvoiceNo());

        // Phát hành = tự gửi CQT + đánh dấu PENDING trạng thái CQT.
        try {
            einvoiceService.sendToCqt(result.getInvoiceNo(), result.getTransactionID());
            order.setCqtStatus("PENDING");
            order.setCqtCheckedAt(System.currentTimeMillis());
            posOrderRepo.save(order);
        } catch (Exception cqt) {
            log.error("[WebIssue] {} đơn {} gửi CQT lỗi: {}", tag, order.getOrderCode(), cqt.getMessage());
        }
        // Auto gửi mail nếu khách khai báo invoiceEmail.
        try {
            invoiceMailService.sendIssuedInvoiceIfConfigured(order);
        } catch (Exception mailErr) {
            log.warn("[WebIssue] auto-send mail HĐ {} lỗi: {}", order.getEInvoiceNo(), mailErr.getMessage());
        }
        return true;
    }

    private void markError(PosOrder order) {
        try {
            order.setEInvoiceStatus("ERROR");
            order.setUpdatedAt(System.currentTimeMillis());
            posOrderRepo.save(order);
        } catch (Exception ignore) { /* best effort */ }
    }

    /** Sao từ EInvoiceController.resolveStore — chọn dải hóa đơn theo cửa hàng. */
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
        if (matched.isPresent()) return matched.get();
        if (active.size() == 1) return active.get(0);
        return null;
    }
}
