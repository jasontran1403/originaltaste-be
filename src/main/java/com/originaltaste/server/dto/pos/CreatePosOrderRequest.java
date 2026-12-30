package com.originaltaste.server.dto.pos;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.originaltaste.server.enumtype.OrderSource;
import jakarta.validation.constraints.*;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

@Data
public class CreatePosOrderRequest {

    private OrderSource orderSource;
    private String note;
    private String paymentMethod;

    private String customerPhone;
    private String customerName;

    @JsonProperty("appOrderCode")
    private String appOrderCode;

    private Long customerDiscountId;
    private Long discountItemProductId;

    private BigDecimal appDiscountAmount;
    private BigDecimal appFinalAmount;
    private BigDecimal manualDiscountAmount;
    private String voucherCode;
    private Long   voucherItemProductId;

    /**
     * ❖ KHÁCH YÊU CẦU XUẤT HÓA ĐƠN?
     */
    @JsonProperty("requestInvoice")
    private Boolean requestInvoice;

    /**
     * Phase 6.2 (Fix #8) — UUID do app sinh khi user bấm Tạo đơn.
     * BE dùng để chặn trùng (double-tap / network retry).
     * null = đơn cũ (chưa upgrade app), BE vẫn tạo bình thường.
     */
    private String clientRequestId;

    @NotNull
    @Size(min = 1)
    private List<OrderItemRequest> items;

    @Data
    public static class OrderItemRequest {

        @NotNull
        private Long productId;

        @NotNull
        @Min(1)
        private Integer quantity;

        private Integer discountPercent;
        private Integer vatPercent;
        private String note;
        private List<VariantSelection> variantSelections;

        private BigDecimal finalUnitPrice;

        private Boolean looseSale;
        private BigDecimal looseQuantity;
        private String looseUnit;
        private String looseMainUnit;
        private Long looseIngredientId;

        /**
         * Phase 6.2 — "MERGED" | "SPLIT" | null.
         * - App POS set giá trị này cho MỌI món là combo (category.isCombo = true)
         *   dựa trên lựa chọn của người tạo đơn trong dialog "Gộp/Tách combo".
         * - Món không phải combo: luôn null, server bỏ qua.
         * - null + isCombo → BACKWARD COMPAT, server vẫn fallback như cũ.
         */
        private String comboSplitMode;

        @Data
        public static class SelectedIngredient {
            @NotNull
            private Long ingredientId;

            @NotNull
            @Min(1)
            private Integer selectedCount;

            private Boolean isAddonIngredient;
            private BigDecimal addonPriceSnapshot;
            private BigDecimal addonBasePrice;
            private String addonName;

            private List<BigDecimal> unitWeights;
        }

        @Data
        public static class VariantSelection {
            @NotNull
            private Long variantId;

            private Boolean isAddonGroup;

            @NotNull
            @Size(min = 1)
            private List<SelectedIngredient> selectedIngredients;
        }
    }
}
