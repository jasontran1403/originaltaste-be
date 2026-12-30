//package com.nhatnam.server.external.service;
//
//import com.nhatnam.server.enumtype.AppPlatform;
//import com.nhatnam.server.external.config.ExternalOrderProperties;
//import com.nhatnam.server.external.entity.PlatformCredential;
//import com.nhatnam.server.external.repository.PlatformCredentialRepository;
//import com.nhatnam.server.service.TelegramNotifier;
//import lombok.RequiredArgsConstructor;
//import lombok.extern.log4j.Log4j2;
//import org.springframework.boot.context.event.ApplicationReadyEvent;
//import org.springframework.context.event.EventListener;
//import org.springframework.scheduling.annotation.Scheduled;
//import org.springframework.stereotype.Service;
//
//import java.util.Date;
//import java.util.Optional;
//
///**
// * ── 2026-12-18 ────────────────────────────────────────────────────────────
// * Lịch tự lấy cookie Grab: 02:00 giờ VN mỗi ngày (cookie Grab hết hạn ~2 ngày).
// *
// * Thành công → lưu cookie mới (GrabAuthService.updateCookie) + báo Telegram.
// * Thất bại (CAPTCHA/OTP/đổi mật khẩu…) → báo Telegram để admin dán cookie tay.
// *
// * Bật bằng config: pos.external-order.grab.auto-login.enabled = true
// */
//@Service
//@RequiredArgsConstructor
//@Log4j2
//public class GrabCookieScheduler {
//
//    private final ExternalOrderProperties props;
//    private final PlatformCredentialRepository credentialRepo;
//    private final GrabCookieRefreshService cookieRefresh;
//    private final GrabAuthService grabAuth;
//    private final TelegramNotifier telegram;
//
//    /**
//     * 2026-12-18: Khi khởi động project — nếu cookie CHƯA CÓ hoặc ĐÃ HẾT HẠN thì
//     * lấy ngay (không chờ 02:00). Cookie còn hạn → giữ, để lịch 02:00 làm mới.
//     * Chạy ở luồng nền (daemon) để không chặn quá trình khởi động app.
//     */
////    @EventListener(ApplicationReadyEvent.class)
////    public void onStartup() {
////        if (!props.isEnabled()
////                || !props.getGrab().isEnabled()
////                || !props.getGrab().getAutoLogin().isEnabled()) {
////            return;
////        }
////        Thread t = new Thread(() -> {
////            try {
////                PlatformCredential cred = credentialRepo.findByPlatform(AppPlatform.GRAB_FOOD).orElse(null);
////                if (needRefreshNow(cred)) {
////                    runRefresh();
////                }
////            } catch (Exception e) {
////                log.error("[GrabCookie] Lỗi kiểm tra cookie lúc khởi động: {}", e.getMessage(), e);
////            }
////        }, "grab-cookie-startup");
////        t.setDaemon(true);
////        t.start();
////    }
//
//    /** true nếu chưa có cookie, hoặc cookie đã hết hạn (theo JWT exp). */
//    private boolean needRefreshNow(PlatformCredential cred) {
//        if (cred == null || cred.getCookie() == null || cred.getCookie().isBlank()) return true;
//        Long exp = cred.getTokenExpiresAt();
//        if (exp == null) exp = grabAuth.parseJwtExpiry(cred.getCookie()).orElse(null);
//        // Không đọc được hạn → giữ cookie hiện có, để lịch 02:00 làm mới.
//        if (exp == null) return false;
//        return System.currentTimeMillis() >= exp;
//    }
//
//    /** 02:00 giờ VN mỗi ngày (cron có thể override qua config). */
////    @Scheduled(cron = "${pos.external-order.grab.auto-login.cron:0 0 2 * * *}",
////               zone = "Asia/Ho_Chi_Minh")
//    public void scheduledRefresh() {
//        if (!props.isEnabled()
//                || !props.getGrab().isEnabled()
//                || !props.getGrab().getAutoLogin().isEnabled()) {
//            return; // tính năng đang tắt
//        }
//        log.info("[GrabCookie] Chạy lịch tự lấy cookie Grab (02:00).");
//        runRefresh();
//    }
//
//    /** Lý do thất bại gần nhất của auto-login (để controller trả về UI). */
//    public String lastAutoLoginError() { return cookieRefresh.getLastError(); }
//
//    /**
//     * Thực thi 1 lần (dùng cho lịch hoặc gọi tay qua API). true nếu lấy cookie OK.
//     */
//    public boolean runRefresh() {
//        PlatformCredential cred = credentialRepo.findByPlatform(AppPlatform.GRAB_FOOD).orElse(null);
//        if (cred == null) {
//            telegram.notifyAdmins("⚠️ <b>Grab auto-login</b>: chưa cấu hình tài khoản (platform_credential GRAB_FOOD).");
//            return false;
//        }
//        try {
//            Optional<String> cookie = cookieRefresh.refreshCookie(cred);
//            if (cookie.isPresent()) {
//                grabAuth.updateCookie(AppPlatform.GRAB_FOOD, cookie.get());
//                Long exp = grabAuth.parseJwtExpiry(cookie.get()).orElse(null);
//                telegram.notifyAdmins("✅ <b>Grab cookie</b> đã tự cập nhật."
//                        + (exp != null ? "\nHạn mới: " + new Date(exp) : ""));
//                log.info("[GrabCookie] Cập nhật cookie thành công. Hạn: {}", exp);
//                return true;
//            }
//            String reason = cookieRefresh.getLastError();
//            telegram.notifyAdmins("❌ <b>Grab auto-login thất bại</b>"
//                    + (reason != null ? "\n" + reason : "")
//                    + "\nCó thể gặp CAPTCHA/OTP/đổi mật khẩu. Vui lòng dán cookie tay ở eOffice.");
//            log.warn("[GrabCookie] Auto-login không lấy được cookie. {}", reason != null ? reason : "");
//            return false;
//        } catch (Exception e) {
//            log.error("[GrabCookie] Lỗi auto-login: {}", e.getMessage(), e);
//            telegram.notifyAdmins("❌ <b>Grab auto-login lỗi</b>: " + e.getMessage());
//            return false;
//        }
//    }
//}
