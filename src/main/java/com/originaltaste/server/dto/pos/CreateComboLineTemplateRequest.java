package com.originaltaste.server.dto.pos;

import com.originaltaste.server.entity.pos.TemplateType;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;
import java.math.BigDecimal;
import java.util.List;

@Data
public class CreateComboLineTemplateRequest {
    private String name;
    private TemplateType type;      // SINGLE | GROUP | POOL — null → SINGLE
    private BigDecimal linePrice;   // GROUP: giá dòng gộp; POOL: default để bulk-set; SINGLE: giá single
    // 2026-12-30 (ý #4): VAT tự do 0..15%; -2 = KCT.
    @Min(value = -2, message = "VAT phải từ 0 đến 15 (hoặc -2 = KCT)")
    @Max(value = 15, message = "VAT phải từ 0 đến 15 (hoặc -2 = KCT)")
    private Integer vatPercent;
    private Integer groupQty;       // Phase 6.1: deprecated, giữ cho backward compat
    private Boolean isActive;
    private List<MemberInput> members;

    @Data
    public static class MemberInput {
        private Long ingredientId;
        private BigDecimal quantityPerPortion;
        private BigDecimal linePriceShare;      // GROUP: share của linePrice; POOL: giá riêng của NL này (TẠI QUÁN)
        private Integer displayOrder;
        private String invoiceNameOverride;     // POOL only: tên hiển thị HĐ (null = dùng tên NL gốc)
        // 2026-12-30 (ý #4): VAT tự do 0..15%; -2 = KCT.
        @Min(value = -2, message = "VAT phải từ 0 đến 15 (hoặc -2 = KCT)")
        @Max(value = 15, message = "VAT phải từ 0 đến 15 (hoặc -2 = KCT)")
        private Integer vatPercent;             // POOL only: VAT riêng; null → service tự set 8%. SINGLE/GROUP: bỏ qua.

        // Phase 7 — Giá dòng HĐ theo kênh app. null = chưa set → fallback về
        // linePriceShare (giá tại quán). Chỉ áp dụng khi store bán kênh đó.
        private BigDecimal linePriceShareShopee;
        private BigDecimal linePriceShareGrab;
        private BigDecimal linePriceShareXanhSm;
    }
}
