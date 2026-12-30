package com.originaltaste.server.entity.pos;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Mẫu "1 dòng hóa đơn" dùng trong combo.
 * - Mỗi template biểu diễn 1 dòng sẽ xuất ra hóa đơn khi khách chọn trong biến thể.
 * - Có thể là single (1 member) hoặc group (N member — gộp N nguyên liệu).
 * - Giá & tên hiển thị cố định ở template, không cho override tại combo.
 * - Member là ingredient + quantityPerPortion + linePrice (chỉ 1 member có giá,
 *   các member còn lại = 0 theo quy ước "giá dồn vào member chính").
 */
@Entity
@Table(name = "combo_line_template")
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class ComboLineTemplate {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * Phase 6.1 — Store sở hữu template (scope giống PosIngredient).
     * Template chỉ hiển thị + dùng được trong store của mình.
     * nullable để backward compat với dữ liệu cũ (sẽ backfill qua migration).
     */
    @Column(name = "store_id")
    private Long storeId;

    /** Tên trên hóa đơn (ví dụ: "Burger tôm", "Sprite 250ml"). */
    @Column(nullable = false, length = 255)
    private String name;

    /**
     * Loại template (Phase 6.1):
     *  - SINGLE: 1 member, tự tạo khi tạo nguyên liệu POS.
     *  - GROUP : N member gộp 1 dòng HĐ (dùng template.name).
     *  - POOL  : N member thành N dòng HĐ riêng; mỗi NL giá + tên override riêng.
     */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    @Builder.Default
    private TemplateType type = TemplateType.SINGLE;

    /** Giá dòng hóa đơn (gross, đã bao thuế). */
    @Column(name = "line_price", nullable = false, precision = 15, scale = 2)
    @Builder.Default
    private BigDecimal linePrice = BigDecimal.ZERO;

    /** Thuế suất (%) — mặc định lấy từ config nếu null. */
    @Column(name = "vat_percent")
    private Integer vatPercent;

    /**
     * Số phần hiển thị trên HĐ khi template là group (override qty).
     * null/0/1 → không override, lấy qty theo lựa chọn thực tế.
     */
    @Column(name = "group_qty")
    private Integer groupQty;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private Boolean isActive = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at")
    private Instant updatedAt;

    // Phase #23.4 — @ToString.Exclude để tránh StackOverflowError vòng lặp
    // Template.toString() → Member.toString() → Template.toString() (@Data cả 2).
    @OneToMany(mappedBy = "template", cascade = CascadeType.ALL,
            orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("displayOrder ASC, id ASC")
    @Builder.Default
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private List<ComboLineTemplateMember> members = new ArrayList<>();

    @PreUpdate
    void onUpdate() { this.updatedAt = Instant.now(); }
}
