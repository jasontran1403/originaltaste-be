package com.originaltaste.server.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class CreateIngredientRequest {
    @NotBlank(message = "Ingredient name is required")
    private String name;

    @NotBlank(message = "Mã nguyên liệu (SKU) là bắt buộc")
    private String sku;

    @NotBlank(message = "Unit is required")
    private String unit;

    @NotNull(message = "Stock quantity is required")
    @PositiveOrZero(message = "Stock quantity must be >= 0")
    private BigDecimal stockQuantity;

    private String imageUrl;
}