package com.originaltaste.server.entity.pos;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;

/**
 * 1 member của ComboLineTemplate — tham chiếu ingredient + SL/phần.
 * Ingredient không trùng trong cùng template (unique constraint).
 */
@Entity
@Table(name = "combo_line_template_member",
        uniqueConstraints = @UniqueConstraint(columnNames = {"template_id", "ingredient_id"}))
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class ComboLineTemplateMember {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Phase #23.4 — @ToString.Exclude để tránh StackOverflowError do vòng lặp
    // Member.toString() → Template.toString() → Member.toString() (vì cả 2 dùng @Data).
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "template_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private ComboLineTemplate template;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ingredient_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private PosIngredient ingredient;

    /** Số lượng nguyên liệu CHO 1 PHẦN (trừ kho khi khách chọn 1 lần). */
    @Column(name = "quantity_per_portion", nullable = false, precision = 10, scale = 2)
    @Builder.Default
    private BigDecimal quantityPerPortion = BigDecimal.ONE;

    /**
     * Giá dòng HĐ phân bổ cho member này — BÁN TẠI QUÁN (default).
     * Theo quy ước: 1 member chính giữ giá template.linePrice, các member còn lại = 0.
     * Admin có thể chia khác nếu muốn (phải tự đảm bảo tổng = linePrice).
     */
    @Column(name = "line_price_share", nullable = false, precision = 15, scale = 2)
    @Builder.Default
    private BigDecimal linePriceShare = BigDecimal.ZERO;

    /** Giá dòng HĐ phân bổ — ShopeeFood. null = dùng linePriceShare (giá tại quán). */
    @Column(name = "line_price_share_shopee", precision = 15, scale = 2)
    private BigDecimal linePriceShareShopee;

    /** Giá dòng HĐ phân bổ — GrabFood. null = dùng linePriceShare. */
    @Column(name = "line_price_share_grab", precision = 15, scale = 2)
    private BigDecimal linePriceShareGrab;

    /** Giá dòng HĐ phân bổ — Xanh SM. null = dùng linePriceShare. */
    @Column(name = "line_price_share_xanh_sm", precision = 15, scale = 2)
    private BigDecimal linePriceShareXanhSm;

    @Column(name = "display_order", nullable = false)
    @Builder.Default
    private Integer displayOrder = 0;

    /**
     * Phase 6.1 — tên hiển thị trên hóa đơn (chỉ dùng cho POOL).
     * null → dùng tên ingredient gốc. Có giá trị → override khi render dòng HĐ.
     * GROUP/SINGLE: bỏ qua trường này.
     */
    @Column(name = "invoice_name_override", length = 255)
    private String invoiceNameOverride;

    /**
     * Phase 6.1 — VAT% riêng cho member (CHỈ POOL).
     * SINGLE/GROUP: null (dùng template.vatPercent).
     * POOL: bắt buộc set khi tạo (service tự fill 8% nếu null).
     * Lúc xuất HĐ: ưu tiên member.vatPercent > template.vatPercent > ingredient.vatPercent > 8.
     */
    @Column(name = "vat_percent")
    private Integer vatPercent;
}
