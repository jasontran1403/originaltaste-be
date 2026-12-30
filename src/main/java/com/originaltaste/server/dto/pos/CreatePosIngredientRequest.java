package com.originaltaste.server.dto.pos;

import com.originaltaste.server.enumtype.IngredientType;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.*;

import java.math.BigDecimal;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class CreatePosIngredientRequest {
    @NotBlank(message = "Tên nguyên liệu không được trống")
    private String name;
    @NotBlank(message = "Mã nguyên liệu (SKU) không được trống")
    private String sku;
    private String imageUrl;
    @Min(value = 0, message = "Tỷ lệ quy đổi phải > 0")
    private BigDecimal unitPerPack;
    private Integer displayOrder;

    private IngredientType ingredientType;  // default MAIN
    private BigDecimal addonPrice;          // default 0
    private String unit;
    // 2026-12-30 (ý #4): VAT tự do 0..15%; -2 = KCT (không chịu thuế).
    @Min(value = -2, message = "VAT phải từ 0 đến 15 (hoặc -2 = KCT)")
    @Max(value = 15, message = "VAT phải từ 0 đến 15 (hoặc -2 = KCT)")
    private Integer vatPercent;             // VAT% khi lên HĐ trong combo; default 8

    // Ý 1 — bán món nóng
    private Boolean hotSaleEnabled;
    private Integer hotSalesPerBag;
    private BigDecimal hotQtyPerSale;
    private String hotSaleUnit;

    // Ý 2 — bán xé lẻ (tỷ lệ quy đổi = unitPerPack, đơn vị bịch = unit)
    private Boolean looseSaleEnabled;
    private String  looseUnit;
}