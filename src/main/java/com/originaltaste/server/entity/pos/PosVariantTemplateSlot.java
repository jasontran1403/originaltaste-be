package com.originaltaste.server.entity.pos;

import jakarta.persistence.*;
import lombok.*;

/**
 * Phase 6.1 — "Slot" trong biến thể = 1 template được admin thêm vào variant,
 * kèm overrideQty + max_select riêng.
 *
 * Khi lưu, backend tự expand slot thành N {@link PosVariantIngredient} rows
 * để giữ tương thích với kho + logic hóa đơn (buildComboLines đọc từ PosVariantIngredient).
 *
 * Load variant để edit: FE đọc danh sách slot để hiển thị đúng; ingredients được
 * derive khi save lại.
 */
@Entity
@Table(name = "pos_variant_template_slot")
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class PosVariantTemplateSlot {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Phase #23.4 — @ToString.Exclude tránh StackOverflowError vòng lặp @Data.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "variant_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private PosVariant variant;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "template_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private ComboLineTemplate template;

    /**
     * Số phần override khi slot này được chọn 1 lần.
     *  - GROUP: nhân vào member.quantityPerPortion để tính stockDeduct per 1 slot pick.
     *           Hiển thị HĐ: "template.name × overrideQty".
     *  - POOL/SINGLE: luôn = 1 (không có ý nghĩa).
     */
    @Column(name = "override_qty", nullable = false)
    @Builder.Default
    private Integer overrideQty = 1;

    /**
     * Max selectable count per slot trong variant này (= maxSelectableCount cũ).
     *  - GROUP/SINGLE: giới hạn số lần khách chọn slot này.
     *  - POOL: áp cho MỖI member khi expand.
     *  - null = không giới hạn riêng (chỉ theo variant.maxSelect).
     */
    @Column(name = "max_select")
    private Integer maxSelect;

    @Column(name = "display_order", nullable = false)
    @Builder.Default
    private Integer displayOrder = 0;
}
