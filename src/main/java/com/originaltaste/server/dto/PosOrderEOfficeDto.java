// src/main/java/com/nhatnam/server/dto/PosOrderEOfficeDto.java
package com.originaltaste.server.dto;

import java.math.BigDecimal;
import java.math.RoundingMode;

public record PosOrderEOfficeDto(
        Long storeId, String storeName, String storeAddress, String storePhone,
        Long orderId, String orderCode, String appOrderCode,
        String customerName, String customerPhone,
        BigDecimal totalAmount, BigDecimal finalAmount, BigDecimal totalVatAmount,
        String orderSource, String paymentMethod, Long createdAt,
        String categoryName, String productName,
        BigDecimal finalUnitPrice, Integer vatPercent,
        BigDecimal itemVatAmount, BigDecimal itemSubtotal,
        BigDecimal discountPercent, Integer quantity,
        Long orderItemId,
        String ingredientName,
        BigDecimal ingredientQty,
        Integer ingredientSelectedCount,
        BigDecimal ingredientAddonPrice,
        BigDecimal ingredientAddonPriceNet
) {

    public record LineAmounts(BigDecimal unitNoTax, BigDecimal amountNoTax,
                              BigDecimal amountWithTax, BigDecimal taxAmount) {

        public static final LineAmounts ZERO = new LineAmounts(
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
    }

    public static LineAmounts calcLine(BigDecimal priceWithTax, BigDecimal qty, Integer taxPercent) {
        BigDecimal price = priceWithTax != null ? priceWithTax : BigDecimal.ZERO;
        BigDecimal q     = qty != null ? qty : BigDecimal.ONE;
        int pct          = taxPercent != null ? taxPercent : 0;

        BigDecimal amountWithTax = price.multiply(q).setScale(0, RoundingMode.HALF_UP);

        if (pct <= 0) {
            BigDecimal unitZero = q.compareTo(BigDecimal.ZERO) > 0
                    ? amountWithTax.divide(q, 0, RoundingMode.HALF_UP)
                    : amountWithTax;
            return new LineAmounts(unitZero, amountWithTax, amountWithTax, BigDecimal.ZERO);
        }

        BigDecimal unitTax = price
                .multiply(BigDecimal.valueOf(pct))
                .divide(BigDecimal.valueOf(100 + pct), 10, RoundingMode.HALF_UP);

        BigDecimal taxAmount   = unitTax.multiply(q).setScale(0, RoundingMode.HALF_UP);
        BigDecimal amountNoTax = amountWithTax.subtract(taxAmount);

        BigDecimal unitNoTax = q.compareTo(BigDecimal.ZERO) > 0
                ? amountNoTax.divide(q, 0, RoundingMode.HALF_UP)
                : amountNoTax;

        return new LineAmounts(unitNoTax, amountNoTax, amountWithTax, taxAmount);
    }

    public LineAmounts itemLine() {
        if (!hasItem()) return LineAmounts.ZERO;
        return calcLine(finalUnitPrice,
                quantity != null ? BigDecimal.valueOf(quantity) : BigDecimal.ONE,
                vatPercent);
    }

    public LineAmounts addonLine() {
        if (!isAddonIngredient()) return LineAmounts.ZERO;
        BigDecimal price = addonNetOrGross();
        if (price == null || price.signum() <= 0) return LineAmounts.ZERO;
        int count = ingredientSelectedCount != null ? ingredientSelectedCount : 0;
        if (count <= 0) return LineAmounts.ZERO;
        return calcLine(price, BigDecimal.valueOf(count), vatPercent);
    }

    public double getDiscount() {
        if (totalAmount == null || finalAmount == null) return 0;
        return totalAmount.subtract(finalAmount).doubleValue();
    }

    public double getFinalAmountValue() {
        return finalAmount != null ? finalAmount.doubleValue() : 0;
    }

    public boolean hasCustomerInfo() {
        return (customerName != null && !customerName.isBlank())
                || (customerPhone != null && !customerPhone.isBlank());
    }

    public boolean hasItem() { return productName != null; }

    public boolean hasIngredient() { return ingredientName != null; }

    public boolean isAddonIngredient() { return ingredientAddonPrice != null; }

    public BigDecimal addonNetOrGross() {
        if (ingredientAddonPriceNet != null) return ingredientAddonPriceNet;
        return ingredientAddonPrice;
    }
}