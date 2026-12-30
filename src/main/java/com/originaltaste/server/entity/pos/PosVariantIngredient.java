package com.originaltaste.server.entity.pos;

import com.originaltaste.server.enumtype.AppPlatform;
import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;

@Entity
@Table(name = "pos_variant_ingredient",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_variant_ing_tplmem",
                columnNames = {"variant_id", "ingredient_id", "template_member_id"}))
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class PosVariantIngredient {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Phase #23.4 — @ToString.Exclude tránh StackOverflowError vòng lặp @Data.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "variant_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private PosVariant variant;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ingredient_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private PosIngredient ingredient;

    // ─── Trừ kho ───────────────────────────────────────────────────────────
    // Số lượng NL trừ kho khi user chọn 1 lần NL này
    // VD: chọn 1 Cheddar → trừ kho 1 lẻ → stockDeductPerUnit = 1
    // RENAMED từ quantityPerUnit → stockDeductPerUnit
    @Column(name = "stock_deduct_per_unit", nullable = false, precision = 10, scale = 2)
    @Builder.Default
    private BigDecimal stockDeductPerUnit = BigDecimal.ONE;

    // ─── Giới hạn riêng của NL này trong nhóm ──────────────────────────────
    // null = không giới hạn riêng (chỉ dùng maxSelect của variant)
    // VD: Hamburger trong nhóm "Chọn loại burger" (maxSelect=1) → null
    //     Cheddar trong nhóm "Chọn 7NL" (maxSelect=7), nhưng Cheddar tối đa 3 → maxSelectableCount=3
    @Column(name = "max_selectable_count")
    private Integer maxSelectableCount;

    // ─── Sub-group: nhóm phụ để giới hạn chung giữa các NL ────────────────
    // TAG để gom các NL có chung giới hạn tổng trong cùng 1 variant
    // VD: Cheddar/Garlic/Thueringer đều có subGroupTag = "sausage"
    //     → tổng 3 loại này không vượt subGroupMaxSelect
    // null = NL không thuộc subgroup nào, không bị giới hạn nhóm
    @Column(name = "sub_group_tag", length = 50)
    private String subGroupTag;

    // Tổng tối đa cho TẤT CẢ NL có cùng subGroupTag trong variant này
    // Chỉ có ý nghĩa khi subGroupTag != null
    // VD: subGroupMaxSelect = 2 → Cheddar + Garlic + Thueringer ≤ 2
    @Column(name = "sub_group_max_select")
    private Integer subGroupMaxSelect;

    @Column(name = "display_order")
    @Builder.Default
    private Integer displayOrder = 0;

    /**
     * COMBO — giá tính hóa đơn của lựa chọn này (trọng số phân bổ giá combo).
     *  - Chỉ dùng khi sản phẩm là combo và nhóm KHÔNG phải addon.
     *  - > 0  → khi bán combo, lựa chọn này ra 1 dòng hóa đơn (giá đã phân bổ).
     *  - null/0 → nguyên liệu đi kèm (vd Salad) → KHÔNG ra dòng hóa đơn.
     * KHÔNG ảnh hưởng giá bán combo; chỉ để tách dòng + thuế trên hóa đơn.
     */
    @Column(name = "combo_price", precision = 15, scale = 2)
    private BigDecimal comboPrice;

    /**
     * COMBO — nhóm hóa đơn: nhiều lựa chọn cùng variant chia sẻ cùng
     * comboInvoiceGroup sẽ GỘP thành 1 dòng hóa đơn với tên = giá trị này,
     * qty = 1, giá = tổng các giá phân bổ.
     *
     *  - null/blank → dòng HĐ riêng biệt, tên = tên gốc nguyên liệu.
     *  - có giá trị → gộp với các lựa chọn cùng group → 1 dòng HĐ.
     *  - Báo cáo/dashboard/thống kê vẫn dùng tên gốc nguyên liệu.
     *  - Chỉ có ý nghĩa cho lựa chọn CÓ comboPrice > 0 (mới ra dòng HĐ).
     */
    @Column(name = "combo_invoice_group", length = 255)
    private String comboInvoiceGroup;

    /**
     * COMBO — số phần hiển thị trên HĐ khi lựa chọn thuộc nhóm gộp.
     * VD: nhóm "Sprite 250ml" gộp 2 lon → comboInvoiceGroupQty = 2
     *     → HĐ: Sprite 250ml, qty=2, đơn giá = tổng phân bổ / 2.
     * null / 0 / 1 → qty mặc định = 1 (không chia).
     * Tất cả ingredient cùng group sẽ có cùng giá trị qty này.
     */
    @Column(name = "combo_invoice_group_qty")
    private Integer comboInvoiceGroupQty;

    // ─── Giá addon RIÊNG của nguyên liệu này TRONG món này ──────────────────
    // Mỗi kênh bán một giá, vì giá trên app thường cao hơn giá tại quán.
    // null = chưa set → rơi về giá tại quán, rồi về PosIngredient.addonPrice
    // Cho phép 0 = tặng kèm miễn phí.
    //
    // Chỉ có ý nghĩa khi variant.isAddonGroup = true.

    /** Giá bán TẠI QUÁN (TAKE_AWAY / DINE_IN). */
    @Column(name = "addon_price_override", precision = 15, scale = 2)
    private BigDecimal addonPriceOverride;

    /** Giá bán trên ShopeeFood. */
    @Column(name = "addon_price_shopee", precision = 15, scale = 2)
    private BigDecimal addonPriceShopee;

    /** Giá bán trên GrabFood. */
    @Column(name = "addon_price_grab", precision = 15, scale = 2)
    private BigDecimal addonPriceGrab;

    /** Giá bán trên Xanh SM Ngon — thêm 2026-11-28. */
    @Column(name = "addon_price_xanh_sm", precision = 15, scale = 2)
    private BigDecimal addonPriceXanhSm;

    // ─── TEMPLATE REFERENCES (Phase 6) ───────────────────────────────────────
    // Combo biến thể BẮT BUỘC thêm nguyên liệu từ ComboLineTemplate.
    // templateId = template nguồn (để trace), templateMemberId = member cụ thể.
    // Các trường HĐ (comboPrice, comboInvoiceGroup, comboInvoiceGroupQty) được
    // AUTO-COPY từ template khi lưu; ko cho sửa cục bộ.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "template_id")
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private ComboLineTemplate template;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "template_member_id")
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private ComboLineTemplateMember templateMember;

    /**
     * Tên nhóm hóa đơn (đã trim), hoặc null nếu không thuộc nhóm nào.
     */
    public String resolveComboInvoiceGroup() {
        if (comboInvoiceGroup != null && !comboInvoiceGroup.isBlank())
            return comboInvoiceGroup.trim();
        return null;
    }

    /** Giá addon mặc định khai báo ở nguyên liệu. Không bao giờ trả null. */
    public BigDecimal defaultAddonPrice() {
        if (ingredient != null && ingredient.getAddonPrice() != null)
            return ingredient.getAddonPrice();
        return BigDecimal.ZERO;
    }

    /** Giá bán tại quán (đã fallback về giá mặc định của nguyên liệu). */
    public BigDecimal resolveAddonPrice() {
        return addonPriceOverride != null ? addonPriceOverride : defaultAddonPrice();
    }

    /**
     * Giá addon theo KÊNH BÁN.
     *
     * @param platform null = bán tại quán; SHOPEE_FOOD / GRAB_FOOD / XANH_SM
     *                 = bán qua app.
     *
     * Fallback cho đơn app: giá app của kênh đó → giá tại quán → giá mặc định
     * của nguyên liệu. Nhờ vậy addon cũ (chưa khai giá app) vẫn bán đúng thay
     * vì trả về 0.
     */
    public BigDecimal resolveAddonPrice(AppPlatform platform) {
        if (platform == AppPlatform.SHOPEE_FOOD && addonPriceShopee != null)
            return addonPriceShopee;
        if (platform == AppPlatform.GRAB_FOOD && addonPriceGrab != null)
            return addonPriceGrab;
        if (platform == AppPlatform.XANH_SM && addonPriceXanhSm != null)
            return addonPriceXanhSm;
        return resolveAddonPrice();
    }
}
