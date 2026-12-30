package com.originaltaste.server.entity.pos;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "pos_order_item")
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class PosOrderItem {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "order_id", nullable = false)
    @ToString.Exclude @EqualsAndHashCode.Exclude
    private PosOrder order;

    // ── SNAPSHOT sản phẩm ──
    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Column(name = "product_name", nullable = false)
    private String productName;

    @Column(name = "product_image_url")
    private String productImageUrl;

    // ── SNAPSHOT giá ──
    @Column(name = "base_price", nullable = false, precision = 10, scale = 2)
    private BigDecimal basePrice;

    @Column(name = "default_price", nullable = false, precision = 10, scale = 2)
    private BigDecimal defaultPrice;

    // 0 / 10 / 20 / 100 (%) hoặc -1 nếu app order
    @Column(name = "discount_percent", nullable = false)
    private Integer discountPercent;

    @Column(name = "final_unit_price", nullable = false, precision = 10, scale = 2)
    private BigDecimal finalUnitPrice;

    @Column(nullable = false)
    private Integer quantity;

    @Column(name = "category_name", length = 100)
    private String categoryName;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal subtotal;

    // ── VAT ──
    @Column(name = "vat_percent", nullable = false)
    @Builder.Default
    private Integer vatPercent = 0;

    @Column(name = "vat_amount", nullable = false, precision = 15, scale = 2)
    @Builder.Default
    private BigDecimal vatAmount = BigDecimal.ZERO;

    // ── NOTE ──
    @Column(columnDefinition = "TEXT")
    private String note;

    // ── Nguyên liệu đã chọn (từ variant selections) ──
    @OneToMany(mappedBy = "orderItem", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    @ToString.Exclude @EqualsAndHashCode.Exclude
    @Builder.Default
    private List<PosOrderItemIngredient> selectedIngredients = new ArrayList<>();

    @Column(name = "addon_amount", precision = 15, scale = 2)
    private BigDecimal addonAmount = BigDecimal.ZERO;

    /** Bán xé lẻ. */
    @Column(name = "loose_sale")
    @Builder.Default
    private Boolean looseSale = false;

    @Column(name = "loose_quantity", precision = 12, scale = 3)
    private BigDecimal looseQuantity;

    @Column(name = "loose_unit", length = 30)
    private String looseUnit;

    @Column(name = "loose_main_unit", length = 30)
    private String looseMainUnit;

    @Column(name = "loose_ingredient_id")
    private Long looseIngredientId;

    /**
     * COMBO: snapshot lúc bán — đánh dấu món này là combo (được tạo từ danh mục combo).
     * Cho biết "đây là một combo" để UI/report filter; KHÔNG còn quyết định tách/gộp
     * hóa đơn (quyền đó đã chuyển sang {@link #comboSplitMode} từ Phase 6.2).
     * Mặc định false → hàng cũ / món thường không đổi.
     */
    @Column(name = "is_combo")
    @Builder.Default
    private Boolean isCombo = false;

    /**
     * Phase 6.2 — Cách hiển thị combo trên hóa đơn, do người tạo đơn chọn trên app POS:
     *   - "MERGED" : 1 dòng HĐ, tên = "Combo ABC (NL1 x1, NL2 x2, ...)"
     *                (hành vi mặc định cho mọi đơn mới)
     *   - "SPLIT"  : N dòng HĐ, mỗi NL có giá/VAT riêng (hành vi POOL cũ)
     *   - null     : BACKWARD COMPAT — fallback về {@link #isCombo}
     *                (true → SPLIT, false → MERGED). Đơn trước Phase 6.2 có giá trị null.
     *
     * Khi sync đơn sang store xuất HĐ, trường này của bản COPY có thể bị ghi đè theo
     * lựa chọn trong sheet "Đồng bộ hóa đơn" (xem SyncInvoiceRequest.comboSplitMode).
     */
    @Column(name = "combo_split_mode", length = 10)
    private String comboSplitMode;

    /**
     * Phase 6.2 — Helper: trả về true nếu món này cần TÁCH thành N dòng trên HĐ.
     * Thứ tự ưu tiên:
     *   1. comboSplitMode (nếu set) — người dùng đã chọn
     *   2. isCombo + có selectedIngredients có comboLinePrice > 0 (hành vi cũ)
     *
     * Dùng trong ViettelEInvoiceService.buildInvoiceLines() để quyết định tách/gộp.
     */
    @Transient
    public boolean shouldSplitOnInvoice() {
        if ("SPLIT".equalsIgnoreCase(comboSplitMode)) return true;
        if ("MERGED".equalsIgnoreCase(comboSplitMode)) return false;
        return Boolean.TRUE.equals(isCombo);
    }
}
