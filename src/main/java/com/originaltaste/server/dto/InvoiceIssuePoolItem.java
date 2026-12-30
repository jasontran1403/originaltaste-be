package com.originaltaste.server.dto;

import com.originaltaste.server.entity.InvoiceIssueTask;
import lombok.*;

import java.math.BigDecimal;

/**
 * 2026-12-30 (Phase #3) — 1 dòng trong "pool hóa đơn đang chờ phát hành".
 * Thứ tự field đúng như yêu cầu hiển thị:
 *   mã đơn hàng → số tiền → thuế → thời gian phát hành.
 */
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class InvoiceIssuePoolItem {

    private Long id;                 // id task (để FE map khi remove)
    private String orderCode;        // MÃ ĐƠN HÀNG
    private BigDecimal amount;       // SỐ TIỀN (tổng gồm thuế)
    private BigDecimal taxAmount;    // THUẾ
    private Long issueAt;            // THỜI GIAN PHÁT HÀNH (epoch ms, = eligibleAt)
    private String kind;             // POS_SYNC | POS_RETAIL | POS_BUSINESS | SALE
    private String status;           // PENDING | PROCESSING

    public static InvoiceIssuePoolItem of(InvoiceIssueTask t) {
        return InvoiceIssuePoolItem.builder()
                .id(t.getId())
                .orderCode(t.getCopyOrderCode())
                .amount(t.getAmount())
                .taxAmount(t.getTaxAmount())
                .issueAt(t.getEligibleAt())
                .kind(t.getKind())
                .status(t.getStatus())
                .build();
    }
}
