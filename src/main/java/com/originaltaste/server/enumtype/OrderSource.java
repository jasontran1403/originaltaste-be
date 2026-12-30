package com.originaltaste.server.enumtype;

public enum OrderSource {
    TAKE_AWAY,       // Khách tại quầy
    DINE_IN,
    OFFLINE,
    SHOPEE_FOOD,   // Đơn từ ShopeeFood
    GRAB_FOOD,     // Đơn từ GrabFood
    XANH_SM;       // Đơn từ Xanh SM Ngon

    /** Đơn bán qua sàn (có phí sàn, có giá riêng theo sàn). */
    public boolean isApp() {
        return this == SHOPEE_FOOD || this == GRAB_FOOD || this == XANH_SM;
    }

    /** Platform tương ứng, null nếu là đơn bán tại quán. */
    public AppPlatform toPlatform() {
        return switch (this) {
            case SHOPEE_FOOD -> AppPlatform.SHOPEE_FOOD;
            case GRAB_FOOD   -> AppPlatform.GRAB_FOOD;
            case XANH_SM     -> AppPlatform.XANH_SM;
            default          -> null;
        };
    }

    /** Tiền tố mã đơn của sàn. */
    public String appOrderCodePrefix() {
        return switch (this) {
            case SHOPEE_FOOD -> "SF-";
            case GRAB_FOOD   -> "GF-";
            case XANH_SM     -> "XS-";
            default          -> "";
        };
    }
}
