package com.originaltaste.server.external.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Cấu hình fetch đơn từ sàn — prefix: pos.external-order
 *
 * Xem application.yml:
 *   pos:
 *     external-order:
 *       enabled: true
 *       poll-interval-ms: 60000
 *       seed-on-first-run: true
 *       grab:
 *         enabled: true
 *         source-store-id: 6
 *         pagination-url: "https://api.grab.com/delvplatformapi/merchant/v1/reports/daily-pagination"
 *         detail-url:     "https://api.grab.com/food/merchant/v3/orders/"
 *         page-size: 50
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "pos.external-order")
public class ExternalOrderProperties {

    /** Bật/tắt toàn bộ tính năng fetch đơn sàn. */
    private boolean enabled = false;

    /** Chu kỳ poll (ms). Mặc định 60s. */
    private long pollIntervalMs = 60_000L;

    /** Giờ bắt đầu chạy trong ngày (giờ VN, 0-23). Mặc định 8. */
    private int activeStartHour = 8;

    /** Giờ kết thúc chạy (giờ VN, 0-23, exclusive). Mặc định 23 → lần chạy cuối ~22:59. */
    private int activeEndHour = 23;

    /**
     * Lần poll đầu tiên (bảng external_order rỗng cho sàn đó):
     * true  → nạp các đơn đang có thành "đã xử lý" (posProcessed=true), KHÔNG đẩy lên POS
     *         (tránh dội hàng chục đơn cũ).
     * false → coi tất cả đơn hiện có là đơn mới, fetch chi tiết + đẩy lên POS.
     */
    private boolean seedOnFirstRun = false;

    private Grab grab = new Grab();

    @Data
    public static class Grab {
        private boolean enabled = true;
        /** Store POS nguồn gán cho đơn Grab. */
        private Long sourceStoreId = 6L;
        private String paginationUrl =
                "https://api.grab.com/delvplatformapi/merchant/v1/reports/daily-pagination";
        private String detailUrl =
                "https://api.grab.com/food/merchant/v3/orders/";
        private int pageSize = 50;

        // 2026-12-25: tạm bỏ module tự lấy cookie Grab (Playwright).
        //   Khi mở lại: uncomment field dưới và cả class AutoLogin bên dưới,
        //   kèm GrabCookieRefreshService / GrabCookieScheduler.
//        /** Cấu hình tự lấy cookie bằng headless browser (Playwright). */
//        private AutoLogin autoLogin = new AutoLogin();
    }

//    /**
//     * 2026-12-18: Tự đăng nhập cổng merchant Grab bằng headless browser để lấy
//     * cookie mới (chạy 02:00 giờ VN mỗi ngày — cookie Grab hết hạn sau ~2 ngày).
//     *
//     * LƯU Ý:
//     *  - Tài khoản/mật khẩu lấy từ bảng platform_credential (đặt qua API
//     *    PUT /api/pos/external-orders/credential/GRAB_FOOD). KHÔNG hardcode.
//     *    Nên mã hóa cột password ở DB.
//     *  - KHÔNG vượt CAPTCHA/OTP/device-check. Nếu Grab chặn → báo Telegram,
//     *    admin dán cookie tay như cũ.
//     *
//     * 2026-12-25: TẠM COMMENT theo yêu cầu — sẽ mở lại sau.
//     */
//    @Data
//    public static class AutoLogin {
//        /** Bật/tắt tính năng tự đăng nhập. Mặc định TẮT cho an toàn. */
//        private boolean enabled = false;
//        /** Cron chạy (giờ VN). Mặc định 02:00 mỗi ngày. */
//        private String cron = "0 0 2 * * *";
//        /** Chạy headless (true) hay mở cửa sổ (false — chỉ để debug tại máy). */
//        private boolean headless = true;
//        /** Timeout điều hướng mỗi bước (ms). */
//        private long navTimeoutMs = 45_000L;
//        /** Số vòng lặp tối đa cho luồng nhiều bước Continue/nhập mật khẩu. */
//        private int maxSteps = 10;
//        /** Trang cổng merchant sau khi đăng nhập. */
//        private String portalUrl = "https://merchant.grab.com/portal";
//        /** URL bắt đầu đăng nhập (trang saved-accounts). cred.loginUrl (nếu có) sẽ override. */
//        private String loginUrl =
//                "https://weblogin.grab.com/merchant/saved-accounts"
//                + "?service_id=MEXUSERS&redirect=https%3A%2F%2Fmerchant.grab.com%2Fportal";
//        /** Đường dẫn trang Đơn hàng (ghép với origin của portalUrl) để kích hoạt
//         *  request api.grab.com mang cookie. Đúng là https://merchant.grab.com/order. */
//        private String ordersPath = "/order";
//        /** Host của request API mang cookie phiên. */
//        private String cookieApiHost = "api.grab.com";
//        /** Tên cookie bắt buộc phải có trong chuỗi (JWT phiên). */
//        private String requiredCookieName = "mexusers_authn_token";
//        /** Thư mục lưu ảnh chụp màn hình khi login lỗi (debug). */
//        private String debugScreenshotDir = "/tmp/grab-login";
//    }
}
