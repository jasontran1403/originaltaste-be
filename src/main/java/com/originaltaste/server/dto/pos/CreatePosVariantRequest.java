package com.originaltaste.server.dto.pos;

import lombok.*;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.List;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class CreatePosVariantRequest {

    @NotNull
    private Long productId;

    @NotNull
    private String groupName;

    @NotNull
    private Integer minSelect;

    @NotNull
    private Integer maxSelect;

    private Boolean allowRepeat;
    private Boolean isAddonGroup;
    private Boolean isDefault;           // ← NEW
    private Integer displayOrder;
    private Boolean isActive;

    @NotNull
    private List<IngredientItem> ingredients;

    /**
     * Phase 6.1 — Danh sách slot template (combo).
     * Nếu set, BE sẽ EXPAND slot thành PosVariantIngredient (ignore `ingredients` field).
     * Nếu null/empty, dùng flow cũ qua `ingredients`.
     */
    private List<TemplateSlotInput> templateSlots;

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class TemplateSlotInput {
        @NotNull
        private Long templateId;
        /** Override qty (GROUP). SINGLE/POOL = 1. Default 1. */
        private Integer overrideQty;
        /** Max select per slot. null = không giới hạn riêng. */
        private Integer maxSelect;
        private Integer displayOrder;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class IngredientItem {
        @NotNull
        private Long ingredientId;
        private BigDecimal stockDeductPerUnit;
        private Integer maxSelectableCount;

        /**
         * Giá addon riêng của nguyên liệu này TRONG món này — MỖI KÊNH MỘT GIÁ.
         *  - null          → chưa set, khi bán sẽ fallback về giá tại quán
         *                    rồi về giá mặc định của nguyên liệu
         *  - số (kể cả 0)  → bán theo giá này
         * Chỉ áp dụng cho nhóm addon (isAddonGroup = true).
         */
        private BigDecimal addonPrice;        // giá bán tại quán
        private BigDecimal addonPriceShopee;  // giá bán ShopeeFood
        private BigDecimal addonPriceGrab;    // giá bán GrabFood
        private BigDecimal addonPriceXanhSm;  // giá bán Xanh SM Ngon
        private Integer displayOrder;
        private String subGroupTag;
        private Integer subGroupMaxSelect;

        /**
         * COMBO — giá tính hóa đơn của lựa chọn này (trọng số phân bổ).
         * Chỉ dùng cho nhóm KHÔNG phải addon của sản phẩm combo.
         * null/0 = nguyên liệu đi kèm, không ra dòng hóa đơn.
         */
        private BigDecimal comboPrice;

        /**
         * COMBO — nhóm hóa đơn. Các lựa chọn cùng nhóm (cùng giá trị)
         * gộp thành 1 dòng HĐ. null/blank = dòng riêng biệt.
         * Chỉ áp dụng cho lựa chọn có comboPrice > 0 (mới ra dòng hóa đơn).
         */
        private String comboInvoiceGroup;

        /** Số phần hiển thị trên dòng HĐ khi thuộc nhóm gộp. null/0 → 1. */
        private Integer comboInvoiceGroupQty;

        // ─── Phase 6: template refs ───
        // BẮT BUỘC với combo: templateMemberId trỏ vào ComboLineTemplateMember.
        // Khi set, các trường HĐ (comboPrice/comboInvoiceGroup/comboInvoiceGroupQty)
        // sẽ bị OVERRIDE bởi giá trị trong template → ignore giá trị FE gửi.
        private Long templateId;
        private Long templateMemberId;
    }
}