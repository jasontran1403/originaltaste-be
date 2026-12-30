package com.originaltaste.server.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * 2026-12-29 — Hàng đợi phát hành hóa đơn PERSISTED vào DB.
 *
 * Trước đây queue chỉ nằm trong memory (ConcurrentLinkedQueue trong
 * InvoiceIssueQueue). Khi restart app, các job đang chờ bị mất → đơn đã sync
 * nhưng chưa phát hành sẽ kẹt ở trạng thái QUEUED vĩnh viễn.
 *
 * Giờ:
 *   - Mỗi lần sync (user bấm "Sync HĐ") tạo 1 record ở bảng này với
 *     eligible_at = now + 15 phút (hoặc max với eligible_at của job mới nhất
 *     + 2 phút cho pool-gap).
 *   - Background scheduler poll bảng này mỗi N giây, lấy record có
 *     eligible_at <= now + status PENDING, process.
 *   - Restart → scheduler tự tiếp tục từ DB, không mất job.
 *
 * Status:
 *   PENDING    — đã enqueue, chờ eligible_at tới
 *   PROCESSING — đang xử lý (claim atomic để tránh race)
 *   DONE       — xử lý xong (HĐ đã phát hành)
 *   FAILED     — thất bại sau khi retry hết
 */
@Entity
@Table(name = "invoice_issue_task",
        indexes = {
                @Index(name = "idx_iit_status_eligible", columnList = "status,eligible_at"),
                @Index(name = "idx_iit_copy_order_id",   columnList = "copy_order_id")
        })
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class InvoiceIssueTask {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * ID đơn cần phát hành:
     *   - POS_SYNC     : id PosOrder bản COPY (store 9)
     *   - POS_RETAIL   : id PosOrder gốc (khách lẻ) phát hành từ web
     *   - POS_BUSINESS : id PosOrder gốc (khách có MST) phát hành từ web
     *   - SALE         : id Order (bán sỉ/lẻ)
     */
    @Column(name = "copy_order_id", nullable = false)
    private Long copyOrderId;

    /** Mã đơn hiển thị trên UI pool. */
    @Column(name = "copy_order_code", length = 80)
    private String copyOrderCode;

    /**
     * Loại task: POS_SYNC | POS_RETAIL | POS_BUSINESS | SALE.
     * Worker dispatch theo giá trị này.
     */
    @Column(name = "kind", length = 30, nullable = false)
    @Builder.Default
    private String kind = "POS_SYNC";

    /** 2026-12-30 (Phase #3) — Số tiền (tổng gồm thuế) để hiển thị trên pool. */
    @Column(name = "amount", precision = 15, scale = 2)
    private java.math.BigDecimal amount;

    /** 2026-12-30 (Phase #3) — Tiền thuế để hiển thị trên pool. */
    @Column(name = "tax_amount", precision = 15, scale = 2)
    private java.math.BigDecimal taxAmount;

    /**
     * 2026-12-30 (Phase #3) — Payload JSON cho các flow phát hành từ WEB cần
     * replay (POS_RETAIL/POS_BUSINESS: BusinessBuyerInfo; SALE: buyerInfo).
     * POS_SYNC không cần → null.
     */
    @Column(name = "payload_json", columnDefinition = "TEXT")
    private String payloadJson;

    /** Thời điểm sớm nhất được phép lấy job này ra chạy (epoch ms). */
    @Column(name = "eligible_at", nullable = false)
    private Long eligibleAt;

    @Column(name = "status", length = 20, nullable = false)
    @Builder.Default
    private String status = "PENDING";

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    @Column(name = "updated_at")
    private Long updatedAt;

    @Column(name = "started_at")
    private Long startedAt;

    @Column(name = "finished_at")
    private Long finishedAt;

    @Column(name = "attempt_count", nullable = false)
    @Builder.Default
    private Integer attemptCount = 0;

    @Column(name = "last_error", length = 1000)
    private String lastError;
}
