package com.originaltaste.server.dto.pos;

import com.originaltaste.server.enumtype.IngredientType;
import lombok.*;

import java.math.BigDecimal;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class PosIngredientResponse {
    private Long id;
    private String name;
    private String sku;
    private String imageUrl;
    private BigDecimal unitPerPack; // Số lẻ trong 1 bịch
    private Boolean isActive;
    private Integer displayOrder;
    private IngredientType ingredientType;
    private BigDecimal addonPrice;
    private String unit;
    private Integer vatPercent;   // VAT% khi lên HĐ trong combo

    // Ý 1 — bán món nóng
    private Boolean hotSaleEnabled;
    private Integer hotSalesPerBag;
    private BigDecimal hotQtyPerSale;
    private String hotSaleUnit;

    // Ý 2 — bán xé lẻ
    private Boolean looseSaleEnabled;
    private String  looseUnit;
}
