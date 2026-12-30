package com.originaltaste.server.dto.pos;

import com.originaltaste.server.entity.pos.TemplateType;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;
import java.util.List;

@Data @Builder
public class ComboLineTemplateResponse {
    private Long id;
    private String name;
    private TemplateType type;
    private BigDecimal linePrice;
    private Integer vatPercent;
    private Integer groupQty;       // Phase 6.1: deprecated, giữ tương thích
    private Boolean isActive;
    private Boolean inUse;          // true nếu có PosVariantIngredient hoặc Slot trỏ vào
    private List<MemberOut> members;

    @Data @Builder
    public static class MemberOut {
        private Long id;
        private Long ingredientId;
        private String ingredientName;
        private String ingredientUnit;
        private BigDecimal quantityPerPortion;
        private BigDecimal linePriceShare;
        private Integer displayOrder;
        private String invoiceNameOverride;     // POOL only
        private Integer vatPercent;             // POOL only; SINGLE/GROUP: null (dùng VAT template)
        // Phase 7 — giá app (null = chưa set, fallback về linePriceShare)
        private BigDecimal linePriceShareShopee;
        private BigDecimal linePriceShareGrab;
        private BigDecimal linePriceShareXanhSm;
    }
}
