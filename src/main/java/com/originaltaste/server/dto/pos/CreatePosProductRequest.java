package com.originaltaste.server.dto.pos;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import java.math.BigDecimal;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class CreatePosProductRequest {
    @NotBlank(message = "Tên sản phẩm không được trống")
    private String name;
    private String sku;
    private String description;
    private String imageUrl;

    @NotNull(message = "Category không được trống")
    private Long categoryId;

    @NotNull(message = "Giá không được trống")
    @DecimalMin(value = "0.0", message = "Giá phải >= 0")
    private BigDecimal basePrice;

    // 2026-12-30 (ý #4): VAT tự do 0..15% (không còn mốc cố định).
    @Builder.Default
    @Min(value = 0, message = "VAT phải từ 0 đến 15")
    @Max(value = 15, message = "VAT phải từ 0 đến 15")
    private Integer vatPercent = 0;

    @Builder.Default
    private Boolean isShopeeFood = false;

    @Builder.Default
    private Boolean isGrabFood = false;

    @Builder.Default
    private Boolean isXanhSm = false;

    private BigDecimal shopeePrice;  // nullable — chỉ gửi khi isShopeeFood=true

    private BigDecimal grabPrice;    // nullable — chỉ gửi khi isGrabFood=true

    private BigDecimal xanhSmPrice;  // nullable — chỉ gửi khi isXanhSm=true

    private String shopeeName;   // bắt buộc khi isShopeeFood=true
    private String grabName;     // bắt buộc khi isGrabFood=true
    private String xanhSmName;   // bắt buộc khi isXanhSm=true

    private Integer displayOrder;
}