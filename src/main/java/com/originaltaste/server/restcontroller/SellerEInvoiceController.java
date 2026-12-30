// src/main/java/com/nhatnam/server/restcontroller/SellerEInvoiceController.java
package com.originaltaste.server.restcontroller;

import com.originaltaste.server.config.InvoiceIssueConfig;
import com.originaltaste.server.dto.response.ApiResponse;
import com.originaltaste.server.einvoice.ViettelEInvoiceConfig;
import com.originaltaste.server.einvoice.service.ViettelEInvoiceService;
import com.originaltaste.server.entity.Order;
import com.originaltaste.server.repository.OrderRepository;
import com.originaltaste.server.service.SaleInvoiceIssueService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/seller/einvoice")
@RequiredArgsConstructor
public class SellerEInvoiceController {

    private final SaleInvoiceIssueService saleIssueService;
    private final OrderRepository orderRepo;
    private final ViettelEInvoiceConfig viettelConfig;
    private final InvoiceIssueConfig issueConfig;
    private final ViettelEInvoiceService einvoiceService;

    @PostMapping("/issue/{orderId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> issue(@PathVariable Long orderId) {
        try {
            saleIssueService.validateAndEnqueue(orderId);
            boolean draft = issueConfig.isSaleDraftOnly();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("queued", true);
            m.put("draft", draft);
            String msg = draft
                    ? "Đã đưa vào phòng chờ phát hành — sẽ lưu hóa đơn NHÁP để kiểm tra."
                    : "Đã đưa vào phòng chờ phát hành — sẽ gửi cơ quan thuế.";
            return ResponseEntity.ok(ApiResponse.success(m, msg));
        } catch (RuntimeException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    /**
     * GET /api/seller/einvoice/{orderId}/pdf
     *
     * Trả về file PDF hóa đơn Viettel đã phát hành của đơn sỉ/lẻ.
     * Dùng cho nút "Xem hóa đơn — <số hóa đơn>" trên app.
     */
    @GetMapping("/{orderId}/pdf")
    public ResponseEntity<byte[]> getEInvoicePdf(@PathVariable Long orderId) {
        try {
            Order order = orderRepo.findById(orderId)
                    .orElseThrow(() -> new RuntimeException("Không tìm thấy đơn hàng"));
            String invoiceNo = order.getEInvoiceNo();
            if (invoiceNo == null || invoiceNo.isBlank()) {
                // Nháp chưa có số — Viettel không cấp file representation cho nháp.
                return ResponseEntity.notFound().build();
            }
            String base64 = einvoiceService.getInvoicePdfBase64(
                    invoiceNo, order.getEInvoiceTemplateCode());
            if (base64 == null) return ResponseEntity.notFound().build();
            byte[] pdf = einvoiceService.decodePdfBytes(base64);
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "inline; filename=\"einvoice-" + invoiceNo + ".pdf\"")
                    .contentType(MediaType.APPLICATION_PDF)
                    .contentLength(pdf.length)
                    .body(pdf);
        } catch (Exception e) {
            return ResponseEntity.internalServerError().build();
        }
    }

    @GetMapping("/last-issued-time")
    public ResponseEntity<ApiResponse<Map<String, Object>>> lastIssuedTime() {
        try {
            String series = viettelConfig.invoiceSeriesFor(false);
            Long latest = orderRepo.findMaxEInvoiceIssuedDateBySeries(series, -1L);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("series", series);
            m.put("lastIssuedAt", latest);
            return ResponseEntity.ok(ApiResponse.success(m, "OK"));
        } catch (RuntimeException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }
}
