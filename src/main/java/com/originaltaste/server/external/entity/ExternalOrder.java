package com.originaltaste.server.external.entity;

import com.originaltaste.server.enumtype.AppPlatform;
import jakarta.persistence.*;
import lombok.*;

/**
 * 1 đơn lấy về từ sàn (Grab/Shopee).
 *
 * Vòng đời:
 *   - Khi cron thấy 1 ID chưa có trong bảng → fetch chi tiết → INSERT row này.
 *     serverProcessed = true (đã fetch chi tiết & lưu, KHÔNG fetch lại).
 *   - posProcessed = false  → đơn đang chờ xử lý, HIỂN THỊ lên pos_screen.
 *   - Nhân viên bấm "Xử lý" → posProcessed = true → ẩn khỏi pos_screen.
 *
 * Unique theo (platform, externalId) để idempotent, tránh fetch/đẩy trùng.
 */
@Entity
@Table(name = "external_order",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_external_order_platform_extid",
                columnNames = {"platform", "external_id"}),
        indexes = {
                @Index(name = "idx_external_order_pending",
                        columnList = "platform,pos_processed")
        })
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class ExternalOrder {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(name = "platform", nullable = false, length = 20)
    private AppPlatform platform;

    /** ID đơn phía sàn, vd Grab: "001855343534-C8LJE2KCCU6CTE". */
    @Column(name = "external_id", nullable = false, length = 120)
    private String externalId;

    /** Mã hiển thị ngắn, vd "GF-024". */
    @Column(name = "display_id", length = 40)
    private String displayId;

    @Column(name = "booking_code", length = 60)
    private String bookingCode;

    /** Trạng thái giao phía sàn: ORDER_EXECUTING / COMPLETED / CANCELLED… */
    @Column(name = "delivery_status", length = 40)
    private String deliveryStatus;

    /** Giá hiển thị cho merchant (earnings), vd "142.000". */
    @Column(name = "price_display", length = 40)
    private String priceDisplay;

    /** Earnings dạng số nguyên (VND). */
    @Column(name = "earnings_amount")
    private Long earningsAmount;

    @Column(name = "customer_name", length = 150)
    private String customerName;

    @Column(name = "item_count")
    private Integer itemCount;

    /** createdAt phía sàn (epoch millis). */
    @Column(name = "external_created_at")
    private Long externalCreatedAt;

    /** Store POS nguồn mà đơn này thuộc về (vd store 6). */
    @Column(name = "store_id")
    private Long storeId;

    /** JSON gốc của đơn trong list pagination. */
    @Column(name = "raw_list", columnDefinition = "LONGTEXT")
    private String rawList;

    /** JSON gốc chi tiết đơn (/orders/{id}). */
    @Column(name = "raw_detail", columnDefinition = "LONGTEXT")
    private String rawDetail;

    /** Đã fetch chi tiết & lưu → không fetch lại. */
    @Column(name = "server_processed", nullable = false)
    @Builder.Default
    private Boolean serverProcessed = false;

    /** Nhân viên đã bấm "Xử lý" ở pos_screen → ẩn khỏi màn hình. */
    @Column(name = "pos_processed", nullable = false)
    @Builder.Default
    private Boolean posProcessed = false;

    @Column(name = "pos_processed_at")
    private Long posProcessedAt;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    @Column(name = "updated_at", nullable = false)
    private Long updatedAt;

    @PrePersist
    void onCreate() {
        long now = System.currentTimeMillis();
        if (createdAt == null) createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = System.currentTimeMillis();
    }
}
