package com.originaltaste.server.einvoice.service;

import com.originaltaste.server.entity.Order;
import com.originaltaste.server.repository.OrderRepository;
import com.originaltaste.server.service.TelegramNotifier;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * ── 2026-12-18 ────────────────────────────────────────────────────────────
 * Đồng bộ hóa đơn ĐÃ PHÁT HÀNH cho đơn SỈ/LẺ theo "Cách A":
 *
 *   Kế toán phát hành thủ công trên portal Viettel, rồi cập nhật
 *   transactionUuid thật vào Order.eInvoiceTransactionId (trực tiếp DB).
 *   Service này hỏi Viettel theo transactionUuid để lấy số HĐ về và đánh dấu
 *   đơn là ISSUED.
 *
 * Chạy:
 *   - Tự động 00:00 giờ VN mỗi ngày.
 *   - Hoặc gọi tay qua POST /api/pos/einvoice/sale/reconcile (nút sync trên UI).
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class SaleInvoiceReconcileService {

    private final OrderRepository orderRepo;
    private final ViettelEInvoiceService einvoiceService;
    private final TelegramNotifier telegram;

    /** 00:00 giờ VN mỗi ngày — đồng bộ các đơn có transactionUuid nhưng chưa ISSUED. */
    @Scheduled(cron = "0 0 0 * * *", zone = "Asia/Ho_Chi_Minh")
    public void scheduledReconcile() {
        try {
            int n = reconcileAll();
            if (n > 0) {
                telegram.notifyAdmins("✅ Đồng bộ hóa đơn sỉ/lẻ: cập nhật <b>" + n + "</b> đơn sang ĐÃ PHÁT HÀNH.");
            }
        } catch (Exception e) {
            log.error("[SaleReconcile] Lỗi đồng bộ theo lịch: {}", e.getMessage(), e);
        }
    }

    /** Quét mọi đơn sỉ/lẻ cần đồng bộ → hỏi Viettel. Trả số đơn vừa cập nhật ISSUED. */
    @Transactional
    public int reconcileAll() {
        List<Order> list = orderRepo.findReconcilable();
        int updated = 0;
        for (Order o : list) {
            try {
                if (reconcileOne(o)) updated++;
            } catch (Exception e) {
                log.warn("[SaleReconcile] Đơn {} đồng bộ lỗi: {}",
                        o != null ? o.getOrderCode() : "?", e.getMessage());
            }
        }
        log.info("[SaleReconcile] Quét {} đơn, cập nhật {}.", list.size(), updated);
        return updated;
    }

    /** Đồng bộ 1 đơn. true nếu vừa chuyển sang ISSUED. */
    @Transactional
    public boolean reconcileOne(Order o) {
        if (o == null) return false;
        String tx = o.getEInvoiceTransactionId();
        if (tx == null || tx.isBlank()) return false;
        if ("ISSUED".equals(o.getEInvoiceStatus())) return false;

        Optional<Map<String, Object>> res = einvoiceService.getIssuedInvoiceByTransactionUuid(tx);
        if (res.isEmpty()) return false;

        Map<String, Object> inv = res.get();
        String invoiceNo = (String) inv.get("invoiceNo");
        if (invoiceNo == null || invoiceNo.isBlank()) return false;

        o.setEInvoiceNo(invoiceNo);
        o.setEInvoiceStatus("ISSUED");
        Object issued = inv.get("invoiceIssuedDate");
        if (issued instanceof Long) o.setEInvoiceIssuedDate((Long) issued);
        else if (o.getEInvoiceIssuedDate() == null) o.setEInvoiceIssuedDate(System.currentTimeMillis());
        if (inv.get("templateCode") != null) o.setEInvoiceTemplateCode((String) inv.get("templateCode"));
        if (inv.get("invoiceSeries") != null) o.setEInvoiceSeries((String) inv.get("invoiceSeries"));
        orderRepo.save(o);
        log.info("[SaleReconcile] Đơn {} → ISSUED, số HĐ {}.", o.getOrderCode(), invoiceNo);
        return true;
    }
}
