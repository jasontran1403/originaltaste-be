package com.originaltaste.server.dto;

import lombok.*;

/**
 * 2026-12-30 (Phase #3) — Message realtime phát qua WS tới
 * /topic/einvoice/issue-pool.
 *
 * type:
 *   "added"   — 1 đơn vừa được đưa vào pool (item != null)
 *   "removed" — 1 đơn đã phát hành xong / bị bỏ khỏi pool (id != null)
 *   "failed"  — 1 đơn phát hành lỗi (id != null, error có thể có) — UI bỏ khỏi
 *               pool và báo lỗi cho người dùng.
 */
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class InvoiceIssuePoolEvent {
    private String type;                 // added | removed | failed
    private Long id;                     // task id (removed/failed)
    private String orderCode;            // tiện cho UI toast
    private InvoiceIssuePoolItem item;   // added
    private String error;                // failed
}
