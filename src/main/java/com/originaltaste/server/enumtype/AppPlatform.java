package com.originaltaste.server.enumtype;

/**
 * Các sàn giao đồ ăn mà cửa hàng bán qua.
 *
 * Mỗi platform tương ứng:
 *   • 1 cột tỷ lệ phí sàn trên {@link com.originaltaste.server.entity.pos.PosStore}
 *   • 1 cờ bán/không bán + 1 dòng giá trên
 *     {@link com.originaltaste.server.entity.pos.PosAppMenu}
 *   • 1 giá addon riêng trên
 *     {@link com.originaltaste.server.entity.pos.PosVariantIngredient}
 *   • 1 giá trị {@link OrderSource} cùng tên
 */
public enum AppPlatform {
    SHOPEE_FOOD,
    GRAB_FOOD,
    /** Xanh SM Ngon — thêm 2026-11-28. */
    XANH_SM
}
