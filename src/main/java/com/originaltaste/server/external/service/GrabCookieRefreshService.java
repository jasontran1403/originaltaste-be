//package com.nhatnam.server.external.service;
//
//import com.microsoft.playwright.*;
//import com.microsoft.playwright.options.AriaRole;
//import com.microsoft.playwright.options.Cookie;
//import com.nhatnam.server.external.config.ExternalOrderProperties;
//import com.nhatnam.server.external.entity.PlatformCredential;
//import lombok.RequiredArgsConstructor;
//import lombok.extern.log4j.Log4j2;
//import org.springframework.stereotype.Service;
//
//import java.nio.file.Paths;
//import java.util.List;
//import java.util.Optional;
//import java.util.concurrent.atomic.AtomicReference;
//
///**
// * ── 2026-12-18 ────────────────────────────────────────────────────────────
// * Tự đăng nhập cổng merchant Grab bằng headless browser (Playwright) để lấy
// * chuỗi Cookie phiên mới, thay cho việc admin dán tay mỗi ngày.
// *
// * Luồng (bám theo thao tác tay của admin):
// *   1. Mở trang saved-accounts (đã lưu tài khoản) → "Welcome back, &lt;email&gt;".
// *   2. Lặp tối đa maxSteps: nếu thấy ô mật khẩu → nhập mật khẩu + Continue;
// *      nếu thấy nút Continue → bấm; cho tới khi vào được /portal.
// *   3. Vào trang Đơn hàng để kích hoạt request api.grab.com → chộp header
// *      "cookie" của chính request đó (đúng chuỗi trình duyệt gửi đi).
// *   4. Fallback: dựng chuỗi cookie từ context.cookies(api.grab.com).
// *
// * KHÔNG xử lý CAPTCHA/OTP/device-check. Nếu gặp → trả empty (caller báo Telegram).
// * Tài khoản/mật khẩu lấy từ {@link PlatformCredential} (DB), không hardcode.
// *
// * Yêu cầu: thư viện com.microsoft.playwright:playwright + đã cài Chromium
// *   (mvn exec hoặc Playwright.create() tự tải lần đầu). Xem README.
// */
//@Service
//@RequiredArgsConstructor
//@Log4j2
//public class GrabCookieRefreshService {
//
//    private final ExternalOrderProperties props;
//
//    /** Lý do thất bại gần nhất (để hiển thị trên UI / log). null = chưa có lỗi. */
//    private volatile String lastError;
//    public String getLastError() { return lastError; }
//
//    /** User-Agent Chrome thật — tránh "HeadlessChrome" bị Grab nghi là bot. */
//    private static final String UA =
//            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
//                    + "(KHTML, like Gecko) Chrome/129.0.0.0 Safari/537.36";
//
//    /**
//     * Thực hiện đăng nhập và trả chuỗi Cookie mới. Empty nếu thất bại
//     * (thiếu cấu hình, bị chặn CAPTCHA/OTP, hoặc không lấy được cookie).
//     */
//    public Optional<String> refreshCookie(PlatformCredential cred) {
//        ExternalOrderProperties.AutoLogin cfg = props.getGrab().getAutoLogin();
//        lastError = null;
//
//        if (cred == null || isBlank(cred.getUsername()) || isBlank(cred.getPassword())) {
//            lastError = "Thiếu username/password trong platform_credential.";
//            log.warn("[GrabLogin] {} — bỏ qua auto-login.", lastError);
//            return Optional.empty();
//        }
//        String loginUrl = !isBlank(cred.getLoginUrl()) ? cred.getLoginUrl() : cfg.getLoginUrl();
//        String email = cred.getUsername().trim();
//        String password = cred.getPassword();
//
//        log.info("[GrabLogin] Bắt đầu auto-login Grab cho {} (headless={}). loginUrl={}",
//                email, cfg.isHeadless(), loginUrl);
//
//        try (Playwright pw = Playwright.create()) {
//            Browser browser = pw.chromium().launch(new BrowserType.LaunchOptions()
//                    .setHeadless(cfg.isHeadless())
//                    .setArgs(List.of(
//                            "--disable-blink-features=AutomationControlled",
//                            "--no-sandbox",
//                            "--disable-dev-shm-usage")));
//            BrowserContext ctx = browser.newContext(new Browser.NewContextOptions()
//                    .setLocale("vi-VN")
//                    .setViewportSize(1366, 850)
//                    .setUserAgent(UA));
//            Page page = ctx.newPage();
//            // Thao tác click/fill chỉ chờ tối đa 10s (navigate vẫn dùng navTimeoutMs riêng)
//            //   → một bước sai không ngốn 45s khiến cả phiên treo nhiều phút.
//            page.setDefaultTimeout(10_000);
//
//            // Chộp cookie ngay từ request đầu tiên gửi tới api.grab.com có token.
//            AtomicReference<String> captured = new AtomicReference<>(null);
//            page.onRequest(req -> {
//                if (captured.get() != null) return;
//                if (!req.url().contains(cfg.getCookieApiHost())) return;
//                String c = req.headers().get("cookie");
//                if (c != null && c.contains(cfg.getRequiredCookieName())) {
//                    captured.set(c);
//                    log.info("[GrabLogin] Đã chộp cookie từ request {}.", shorten(req.url()));
//                }
//            });
//
//            page.navigate(loginUrl, new Page.NavigateOptions().setTimeout(cfg.getNavTimeoutMs()));
//            try {
//                page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE,
//                        new Page.WaitForLoadStateOptions().setTimeout(cfg.getNavTimeoutMs()));
//            } catch (Exception ignore) { /* vẫn tiếp tục */ }
//            log.info("[GrabLogin] Đã mở login, URL hiện tại: {}", page.url());
//
//            // ── Luồng đăng nhập Grab (theo thao tác tay):
//            //   • Máy mới:  username → Continue → password → Continue → dashboard.
//            //   • Đã lưu TK: trang "Welcome back" → Continue → password → Continue → dashboard.
//            //   Nhận diện theo Ô ĐANG HIỆN (SPA không đổi URL giữa các bước).
//            long deadline = System.currentTimeMillis() + 90_000L;   // trần tổng 90s cho cả vòng
//            boolean onDashboard = false;
//            for (int step = 0; step < cfg.getMaxSteps() && captured.get() == null; step++) {
//                if (System.currentTimeMillis() > deadline) {
//                    log.warn("[GrabLogin] Quá 90s chưa xong — dừng vòng đăng nhập.");
//                    break;
//                }
//                page.waitForTimeout(1200);
//                String url = page.url();
//                log.info("[GrabLogin] Bước {}/{}: URL={}", step, cfg.getMaxSteps(), url);
//
//                if (looksBlocked(page)) {
//                    String path = dumpDebug(page, cfg, "blocked");
//                    lastError = "Gặp CAPTCHA/OTP/xác thực thiết bị — không thể tự vượt, cần dán cookie tay."
//                            + (path != null ? " Ảnh: " + path : "");
//                    log.warn("[GrabLogin] {}", lastError);
//                    browser.close();
//                    return Optional.empty();
//                }
//
//                // Đã vào trang của merchant.grab.com (dashboard) → thoát vòng để mở trang đơn hàng.
//                if (url.contains("merchant.grab.com")) { onDashboard = true; break; }
//
//                // 1) Ô USERNAME — trang Grab dùng id="Username", placeholder tiếng Việt,
//                //    class ant-input (KHÔNG có name/placeholder 'username', KHÔNG type=email).
//                Locator userBox = page.locator(
//                        "#Username, input.ant-input[type='text'], input[placeholder*='đăng nhập'], input[placeholder*='username' i]");
//                // 2) Ô PASSWORD — LOẠI ô ẩn mồi (class styles__hiddenInput luôn có sẵn ở trang username).
//                Locator pwd = page.locator("input[type='password']:not([class*='hidden'])");
//                int nUser = userBox.count(), nPwd = pwd.count();
//                boolean userVis = nUser > 0 && safeVisible(userBox.first());
//                boolean pwdVis  = nPwd  > 0 && safeVisible(pwd.first());
//                log.info("[GrabLogin] Bước {}: user(hiện={}), pwd(hiện={}).", step, userVis, pwdVis);
//
//                if (userVis) {
//                    if (isBlank(safeValue(userBox.first()))) userBox.first().fill(email);
//                    log.info("[GrabLogin] Bước {}: đã điền username, bấm Tiếp tục.", step);
//                    if (!clickContinue(page)) userBox.first().press("Enter");
//                    continue;
//                }
//                if (pwdVis) {
//                    if (isBlank(safeValue(pwd.first()))) pwd.first().fill(password);
//                    log.info("[GrabLogin] Bước {}: đã điền mật khẩu, bấm Tiếp tục.", step);
//                    if (!clickContinue(page)) pwd.first().press("Enter");
//                    continue;
//                }
//
//                // 3) Trang "Welcome back" (tài khoản đã lưu) — chỉ có nút Tiếp tục.
//                if (clickContinue(page)) { log.info("[GrabLogin] Bước {}: bấm Tiếp tục (welcome-back).", step); continue; }
//
//                log.info("[GrabLogin] Bước {}: chưa khớp ô nào, chờ trang chuyển.", step);
//            }
//
//            // Vào dashboard → đóng modal chào mừng (nếu có) rồi mở trang Đơn hàng để
//            //   kích hoạt request api.grab.com mang cookie. URL đúng là merchant.grab.com/order.
//            if (captured.get() == null) {
//                try {
//                    if (onDashboard) closeWelcomeModal(page);
//                    String ordersUrl = originOf(cfg.getPortalUrl()) + ensureSlash(cfg.getOrdersPath());
//                    log.info("[GrabLogin] Mở trang đơn hàng: {}", ordersUrl);
//                    page.navigate(ordersUrl, new Page.NavigateOptions().setTimeout(cfg.getNavTimeoutMs()));
//                    page.waitForTimeout(4000);
//                } catch (Exception e) {
//                    log.debug("[GrabLogin] Mở trang đơn hàng lỗi: {}", e.getMessage());
//                }
//            }
//
//            // Chờ thêm một nhịp để request api.grab.com xảy ra.
//            for (int i = 0; i < 6 && captured.get() == null; i++) page.waitForTimeout(1000);
//
//            String cookie = captured.get();
//
//            // Fallback: dựng chuỗi cookie từ context nếu chưa chộp được từ request.
//            if (cookie == null) {
//                cookie = buildCookieFromContext(ctx, cfg);
//            }
//
//            if (cookie == null || !cookie.contains(cfg.getRequiredCookieName())) {
//                String url = safeUrl(page), title = safeTitle(page);
//                String path = dumpDebug(page, cfg, "no-cookie");
//                lastError = "Không lấy được cookie hợp lệ (thiếu " + cfg.getRequiredCookieName()
//                        + "). URL cuối: " + url + " | tiêu đề: " + title
//                        + (path != null ? " | ảnh+HTML: " + path : "");
//                log.warn("[GrabLogin] {}", lastError);
//                browser.close();
//                return Optional.empty();
//            }
//
//            log.info("[GrabLogin] Lấy cookie thành công ({} ký tự).", cookie.length());
//            browser.close();
//            return Optional.of(cookie);
//
//        } catch (Exception e) {
//            lastError = "Lỗi auto-login: " + e.getMessage();
//            log.error("[GrabLogin] {}", lastError, e);
//            return Optional.empty();
//        }
//    }
//
//    // ── Helpers ───────────────────────────────────────────────────────────
//
//    /** Bấm nút "Continue" (nhiều biến thể). true nếu bấm được. */
//    private boolean clickContinue(Page page) {
//        // Nút submit: "Tiếp tục" (vi) hoặc "Continue" (en). Bị disabled tới khi điền xong
//        //   → click sẽ tự chờ nút enable (tối đa 10s) rồi mới bấm.
//        for (String name : new String[]{"Tiếp tục", "Continue"}) {
//            try {
//                Locator byRole = page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(name));
//                if (byRole.count() > 0 && safeVisible(byRole.first())) { byRole.first().click(); return true; }
//            } catch (Exception ignore) { }
//        }
//        try {
//            Locator byText = page.locator("button:has-text('Tiếp tục'), button:has-text('Continue')");
//            if (byText.count() > 0 && safeVisible(byText.first())) { byText.first().click(); return true; }
//        } catch (Exception ignore) { }
//        return false;
//    }
//
//    /** Nhận diện trang chặn (CAPTCHA/OTP/xác thực thiết bị) — để KHÔNG tự vượt. */
//    private boolean looksBlocked(Page page) {
//        try {
//            String body = page.content().toLowerCase();
//            if (page.locator("iframe[src*='captcha'], iframe[title*='captcha'], div[class*='captcha']").count() > 0)
//                return true;
//            return body.contains("verify it's you") || body.contains("verify your identity")
//                    || body.contains("one-time password") || body.contains("otp")
//                    || body.contains("mã xác thực") || body.contains("xác minh");
//        } catch (Exception e) {
//            return false;
//        }
//    }
//
//    /** Ghép chuỗi "name=value; …" từ cookies của context cho host api.grab.com. */
//    private String buildCookieFromContext(BrowserContext ctx, ExternalOrderProperties.AutoLogin cfg) {
//        try {
//            List<Cookie> cookies = ctx.cookies("https://" + cfg.getCookieApiHost() + "/");
//            if (cookies == null || cookies.isEmpty()) return null;
//            StringBuilder sb = new StringBuilder();
//            for (Cookie c : cookies) {
//                if (c.name == null || c.value == null) continue;
//                if (sb.length() > 0) sb.append("; ");
//                sb.append(c.name).append('=').append(c.value);
//            }
//            String s = sb.toString();
//            return s.isBlank() ? null : s;
//        } catch (Exception e) {
//            log.debug("[GrabLogin] buildCookieFromContext lỗi: {}", e.getMessage());
//            return null;
//        }
//    }
//
//    /** Lưu ảnh chụp màn hình + HTML trang để soi lỗi; trả đường dẫn ảnh (tuyệt đối) hoặc null. */
//    private String dumpDebug(Page page, ExternalOrderProperties.AutoLogin cfg, String tag) {
//        String base = "grab-" + tag + "-" + System.currentTimeMillis();
//        java.nio.file.Path dir = resolveDebugDir(cfg);
//        try {
//            java.nio.file.Files.createDirectories(dir);
//            java.nio.file.Path png = dir.resolve(base + ".png");
//            page.screenshot(new Page.ScreenshotOptions().setPath(png).setFullPage(true));
//            try { java.nio.file.Files.writeString(dir.resolve(base + ".html"), page.content()); }
//            catch (Exception ignore) { /* HTML là phụ */ }
//            String abs = png.toAbsolutePath().toString();
//            log.info("[GrabLogin] Đã lưu ảnh + HTML debug: {}", abs);
//            return abs;
//        } catch (Exception e) {
//            log.debug("[GrabLogin] Không lưu được debug: {}", e.getMessage());
//            return null;
//        }
//    }
//
//    /** Thư mục debug: dùng cfg nếu là đường dẫn tuyệt đối (vd Linux /tmp/...),
//     *  còn lại (vd "/tmp/..." trên Windows không có ổ đĩa) → fallback temp dir của hệ điều hành. */
//    private java.nio.file.Path resolveDebugDir(ExternalOrderProperties.AutoLogin cfg) {
//        try {
//            String d = cfg.getDebugScreenshotDir();
//            if (d != null && !d.isBlank()) {
//                java.nio.file.Path p = Paths.get(d);
//                if (p.isAbsolute()) return p;
//            }
//        } catch (Exception ignore) { /* dùng fallback */ }
//        return Paths.get(System.getProperty("java.io.tmpdir"), "grab-login");
//    }
//
//    private static String safeUrl(Page page)   { try { return page.url();   } catch (Exception e) { return "?"; } }
//    private static String safeTitle(Page page) { try { return page.title(); } catch (Exception e) { return "?"; } }
//
//    private static boolean safeVisible(Locator l) {
//        try { return l.isVisible(); } catch (Exception e) { return false; }
//    }
//
//    private static String safeValue(Locator l) {
//        try { return l.inputValue(); } catch (Exception e) { return null; }
//    }
//
//    /** Đóng modal "Chào mừng… GrabMerchant Portal" trên dashboard (nếu hiện). Không bắt buộc. */
//    private void closeWelcomeModal(Page page) {
//        String[] sels = {
//                "button[aria-label='Close']", "button[aria-label='close']",
//                "button:has-text('Đóng')", "button:has-text('Close')",
//                "[class*='modal'] [class*='close']",
//        };
//        for (String s : sels) {
//            try {
//                Locator x = page.locator(s);
//                if (x.count() > 0 && x.first().isVisible()) {
//                    x.first().click(new Locator.ClickOptions().setTimeout(2500));
//                    log.info("[GrabLogin] Đã đóng modal chào mừng ({}).", s);
//                    page.waitForTimeout(500);
//                    return;
//                }
//            } catch (Exception ignore) { /* thử selector kế */ }
//        }
//    }
//
//    /** Lấy origin "scheme://host[:port]" từ 1 URL (vd https://merchant.grab.com/portal → https://merchant.grab.com). */
//    private static String originOf(String url) {
//        try {
//            java.net.URI u = java.net.URI.create(url);
//            String scheme = u.getScheme() != null ? u.getScheme() : "https";
//            String host = u.getHost();
//            int port = u.getPort();
//            return scheme + "://" + host + (port > 0 ? ":" + port : "");
//        } catch (Exception e) {
//            return url.replaceAll("(https?://[^/]+).*", "$1");
//        }
//    }
//
//    private static String ensureSlash(String path) {
//        if (path == null || path.isBlank()) return "/order";
//        return path.startsWith("/") ? path : "/" + path;
//    }
//
//    private static boolean isBlank(String s) { return s == null || s.trim().isEmpty(); }
//
//    private static String shorten(String url) {
//        return url.length() > 80 ? url.substring(0, 80) + "…" : url;
//    }
//}