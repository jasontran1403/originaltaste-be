package com.originaltaste.server.dto.pos;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.*;
import java.math.BigDecimal;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class UpdatePosProductRequest {
    private String name;
    private String sku;
    private String description;
    private String imageUrl;
    private Long categoryId;
    private BigDecimal basePrice;
    private Boolean isActive;
    private Integer displayOrder;
    // 2026-12-30 (ý #4): VAT tự do 0..15%.
    @Min(value = 0, message = "VAT phải từ 0 đến 15")
    @Max(value = 15, message = "VAT phải từ 0 đến 15")
    private Integer vatPercent;
    private Boolean isShopeeFood;  // nullable — chỉ gửi khi thay đổi
    private Boolean isGrabFood;
    private Boolean isXanhSm;
    private BigDecimal shopeePrice;
    private BigDecimal grabPrice;
    private BigDecimal xanhSmPrice;
    private String shopeeName;
    private String grabName;
    private String xanhSmName;
}
