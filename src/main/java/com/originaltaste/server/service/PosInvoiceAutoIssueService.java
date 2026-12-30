// src/main/java/com/nhatnam/server/service/PosInvoiceAutoIssueService.java
package com.originaltaste.server.service;

import com.originaltaste.server.config.PosInvoiceCopyConfig;
import com.originaltaste.server.einvoice.dto.EInvoiceRequestDto;
import com.originaltaste.server.einvoice.entity.EInvoiceStore;
import com.originaltaste.server.einvoice.repository.EInvoiceStoreRepository;
import com.originaltaste.server.einvoice.service.InvoiceMailService;
import com.originaltaste.server.einvoice.service.ViettelEInvoiceService;
import com.originaltaste.server.entity.pos.PosOrder;
import com.originaltaste.server.repository.pos.PosOrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class PosInvoiceAutoIssueService {

    private final PosOrderRepository orderRepo;
    private final PosInvoiceCopyConfig invoiceCopyConfig;
    private final ViettelEInvoiceService einvoiceService;
    private final EInvoiceStoreRepository einvoiceStoreRepository;
    private final InvoiceIssueQueue issueQueue;
    private final InvoiceMailService invoiceMailService;
    private final ObjectProvider<PosInvoiceAutoIssueService> selfProvider;

    /**
     * 2026-12-29 — Enqueue 1 bản copy vào bảng invoice_issue_task. Queue
     * PERSIST vào DB (sống sót qua restart), tự tính eligibleAt theo rule
     * initialDelay (15 phút) + poolGap (2 phút) giữa các job (xem
     * InvoiceIssueQueue.submitPosJob).
     */
    public void issueAndSendCqt(Long triggerCopyId) {
        PosOrder copy = orderRepo.findById(triggerCopyId).orElse(null);
        String code = copy != null ? copy.getOrderCode() : null;
        java.math.BigDecimal amount = copy != null ? copy.getFinalAmount() : null;
        java.math.BigDecimal tax    = copy != null ? copy.getTotalVatAmount() : null;
        issueQueue.submitPosJob(triggerCopyId, code, amount, tax);
    }

    public boolean issueOne(Long copyOrderId) {
        PosInvoiceAutoIssueService self = selfProvider.getObject();
        // 2026-12-30 (Phase #7) — claimForIssue là UPDATE ... WHERE id = copyId.
        // Nếu bản copy đã bị XÓA (user xóa đơn đồng bộ) → 0 dòng khớp → bỏ qua,
        // KHÔNG phát hành. Cũng bỏ qua nếu đã phát hành / đang xử lý (chống trùng).
        if (!self.tryClaim(copyOrderId)) {
            boolean stillExists = orderRepo.existsById(copyOrderId);
            if (!stillExists) {
                log.info("[AutoIssue] Bỏ qua đơn copy #{} — đơn đã bị XÓA, KHÔNG phát hành.", copyOrderId);
            } else {
                log.info("[AutoIssue] Bỏ qua đơn copy #{} — đã phát hành hoặc đang xử lý (chống trùng).",
                        copyOrderId);
            }
            return true;
        }
        return self.doIssue(copyOrderId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean tryClaim(Long copyOrderId) {
        return orderRepo.claimForIssue(copyOrderId) > 0;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void releaseClaim(Long copyOrderId) {
        orderRepo.findById(copyOrderId).ifPresent(o -> {
            if ("ISSUING".equals(o.getEInvoiceStatus())) {
                o.setEInvoiceStatus("ERROR");
                orderRepo.save(o);
            }
        });
    }

    @Transactional
    public boolean doIssue(Long copyOrderId) {
        PosOrder copy = orderRepo.findById(copyOrderId).orElse(null);
        if (copy == null) {
            log.error("[AutoIssue] Không tìm thấy đơn copy #{} để phát hành", copyOrderId);
            return false;
        }
        if (copy.getEInvoiceNo() != null && !copy.getEInvoiceNo().isBlank()) {
            // Idempotent: nếu copy đã có HĐ, đồng bộ lại trạng thái lên source
            // (phòng case source bị stuck ở QUEUED do một lần retry trước đó).
            propagateInvoiceToSource(copy);
            return true;
        }

        String series = invoiceCopyConfig.getTargetInvoiceSeries();
        EInvoiceStore store = einvoiceStoreRepository.findByInvoiceSeries(series).orElse(null);
        if (store == null) {
            log.error("[AutoIssue] Không tìm thấy dải {} trong einvoice_store — bỏ qua tự phát hành đơn {}",
                    series, copy.getOrderCode());
            copy.setEInvoiceStatus("ERROR");
            orderRepo.save(copy);
            propagateErrorToSource(copy);
            return false;
        }

        EInvoiceRequestDto.EInvoiceResult result;
        try {
            boolean hasTax = copy.getInvoiceTaxCode() != null && !copy.getInvoiceTaxCode().isBlank();
            if (hasTax) {
                EInvoiceRequestDto.BusinessBuyerInfo buyer = new EInvoiceRequestDto.BusinessBuyerInfo();
                buyer.setTaxCode(copy.getInvoiceTaxCode());
                buyer.setCompanyName(copy.getInvoiceCompanyName());
                buyer.setAddress(copy.getInvoiceAddress());
                buyer.setEmail(copy.getInvoiceEmail());
                buyer.setBusinessLocationId(store.getId());
                result = einvoiceService.createBusinessInvoice(copy, buyer, store, true);
            } else {
                result = einvoiceService.createRetailInvoice(copy, store, true);
            }
        } catch (Exception e) {
            log.error("[AutoIssue] Lỗi tự phát hành đơn {}: {}", copy.getOrderCode(), e.getMessage(), e);
            copy.setEInvoiceStatus("ERROR");
            orderRepo.save(copy);
            propagateErrorToSource(copy);
            return false;
        }

        if (result == null || "ERROR".equals(result.getStatus())) {
            log.error("[AutoIssue] Phát hành thất bại đơn {}: {}", copy.getOrderCode(),
                    result != null ? result.getErrorMessage() : "null");
            copy.setEInvoiceStatus("ERROR");
            orderRepo.save(copy);
            propagateErrorToSource(copy);
            return false;
        }

        copy.setEInvoiceNo(result.getInvoiceNo());
        copy.setEInvoiceIssuedDate(result.getInvoiceIssuedDate());
        copy.setEInvoiceStatus("ISSUED");
        copy.setEInvoiceTemplateCode(result.getTemplateCode());
        copy.setEInvoiceSeries(result.getInvoiceSeries());
        if (result.getTransactionID() != null) {
            copy.setEInvoiceTransactionId(result.getTransactionID());
        }
        orderRepo.save(copy);

        // Propagate kết quả về đơn nguồn — app ở store 6 sẽ hiển thị
        // "HĐ <số hóa đơn>" trên dòng đơn tương ứng khi reload lịch sử ca.
        propagateInvoiceToSource(copy);

        try {
            einvoiceService.sendToCqt(result.getInvoiceNo(), result.getTransactionID());
            // 2026-12-29 — Đánh dấu CQT=PENDING sau khi gửi; app có nút "Kiểm tra CQT"
            // sẽ query Viettel sau để biết CQT đã chấp nhận hay chưa.
            copy.setCqtStatus("PENDING");
            copy.setCqtCheckedAt(System.currentTimeMillis());
            orderRepo.save(copy);
            log.info("[AutoIssue] Đã phát hành + gửi CQT đơn {} → HĐ {} (dải {})",
                    copy.getOrderCode(), result.getInvoiceNo(), result.getInvoiceSeries());
        } catch (Exception cqt) {
            log.error("[AutoIssue] Phát hành OK nhưng gửi CQT lỗi đơn {} HĐ {}: {}",
                    copy.getOrderCode(), result.getInvoiceNo(), cqt.getMessage());
        }
        // 2026-12-29 — Sau khi phát hành thành công (auto từ queue), tự động
        // gửi mail HĐ nếu khách có khai báo invoiceEmail. Khách lẻ / không có
        // email → skip êm. Dùng bản copy để lấy invoiceEmail (đã populate từ
        // source trong PosOrderCopyService).
        try {
            invoiceMailService.sendIssuedInvoiceIfConfigured(copy);
        } catch (Exception mailErr) {
            log.warn("[AutoIssue] auto-send mail HĐ {} lỗi: {}",
                    copy.getEInvoiceNo(), mailErr.getMessage());
        }
        return true;
    }

    /** Ghi kết quả phát hành từ COPY sang đơn NGUỒN cho app render "HĐ <số>". */
    private void propagateInvoiceToSource(PosOrder copy) {
        Long sourceId = copy.getCopySourceOrderId();
        if (sourceId == null) return;
        orderRepo.findById(sourceId).ifPresent(src -> {
            src.setEInvoiceNo(copy.getEInvoiceNo());
            src.setEInvoiceStatus(copy.getEInvoiceStatus());
            src.setEInvoiceIssuedDate(copy.getEInvoiceIssuedDate());
            src.setEInvoiceSeries(copy.getEInvoiceSeries());
            src.setEInvoiceTemplateCode(copy.getEInvoiceTemplateCode());
            if (copy.getEInvoiceTransactionId() != null) {
                src.setEInvoiceTransactionId(copy.getEInvoiceTransactionId());
            }
            // 2026-12-29 — propagate luôn trạng thái CQT để FE đọc trực tiếp từ source.
            if (copy.getCqtStatus() != null)    src.setCqtStatus(copy.getCqtStatus());
            if (copy.getCqtCode() != null)      src.setCqtCode(copy.getCqtCode());
            if (copy.getCqtCheckedAt() != null) src.setCqtCheckedAt(copy.getCqtCheckedAt());
            src.setUpdatedAt(System.currentTimeMillis());
            orderRepo.save(src);
            log.info("[AutoIssue] Propagate HĐ {} từ copy #{} về source #{}",
                    copy.getEInvoiceNo(), copy.getId(), sourceId);
        });
    }

    /** Khi copy lỗi, cũng đánh dấu ERROR trên source để app hiện nút retry. */
    private void propagateErrorToSource(PosOrder copy) {
        Long sourceId = copy.getCopySourceOrderId();
        if (sourceId == null) return;
        orderRepo.findById(sourceId).ifPresent(src -> {
            src.setEInvoiceStatus("ERROR");
            src.setUpdatedAt(System.currentTimeMillis());
            orderRepo.save(src);
        });
    }

}
