package com.originaltaste.server.external.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.originaltaste.server.enumtype.AppPlatform;
// 2026-12-25: bỏ dùng ExternalOrderProperties — chỉ phục vụ AutoLogin đã tắt.
//import com.nhatnam.server.external.config.ExternalOrderProperties;
import com.originaltaste.server.external.entity.PlatformCredential;
import com.originaltaste.server.external.repository.PlatformCredentialRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Quản lý phiên (cookie) làm việc với Grab.
 *
 * Hiện tại: luồng chính là admin dán cookie vào DB mỗi ngày.
 * Service tự DECODE JWT trong cookie để biết hạn (tokenExpiresAt) và cảnh báo
 * khi sắp/đã hết hạn.
 *
 * AUTO-LOGIN: khung sẵn ở {@link #attemptLogin}. Để chạy thật cần biết chính xác
 * request login của Grab (URL, method, body, response). Khi có, điền vào đây —
 * phần còn lại của hệ thống không phải đổi.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class GrabAuthService {

    private final PlatformCredentialRepository credentialRepo;
    private final ObjectMapper mapper;
    // 2026-12-18: auto-login bằng headless browser (Playwright).
//    private final GrabCookieRefreshService cookieRefresh;
    // 2026-12-25: externalProps chỉ cần cho AutoLogin — tạm bỏ cùng module tự lấy cookie.
//    private final ExternalOrderProperties externalProps;

    /** Tên cookie chứa JWT chính của phiên merchant Grab. */
    private static final Pattern JWT_COOKIE =
            Pattern.compile("mexusers_authn_token=([^;]+)");

    /**
     * Lấy cookie hợp lệ để gọi API Grab.
     * - Nếu có cookie và JWT chưa hết hạn → trả cookie.
     * - Nếu hết hạn và có cấu hình auto-login → thử login (hiện chưa bật).
     * - Nếu không có cookie → trả Optional.empty().
     */
    @Transactional
    public Optional<String> getValidCookie() {
        Optional<PlatformCredential> opt = credentialRepo.findByPlatform(AppPlatform.GRAB_FOOD);
        if (opt.isEmpty()) {
            log.warn("[GrabAuth] Chưa cấu hình credential cho GRAB_FOOD. " +
                    "Hãy cập nhật cookie qua API PUT /api/pos/external-orders/credential/GRAB_FOOD.");
            return Optional.empty();
        }
        PlatformCredential cred = opt.get();
        if (Boolean.FALSE.equals(cred.getEnabled())) {
            log.debug("[GrabAuth] Credential GRAB_FOOD đang tắt.");
            return Optional.empty();
        }

        // Cập nhật hạn JWT nếu cookie đổi mà chưa decode.
        Long exp = cred.getTokenExpiresAt();
        if (exp == null && cred.getCookie() != null) {
            exp = parseJwtExpiry(cred.getCookie()).orElse(null);
            if (exp != null) {
                cred.setTokenExpiresAt(exp);
                credentialRepo.save(cred);
            }
        }

        boolean expired = exp != null && System.currentTimeMillis() >= exp;
        if (expired) {
            log.warn("[GrabAuth] Cookie GRAB_FOOD đã hết hạn (exp={}). Thử auto-login…", exp);
            Optional<String> fresh = attemptLogin(cred);
            if (fresh.isPresent()) {
                updateCookie(AppPlatform.GRAB_FOOD, fresh.get());
                return fresh;
            }
            log.warn("[GrabAuth] Auto-login chưa khả dụng — cần cập nhật cookie thủ công.");
            // Vẫn trả cookie cũ để thử (Grab có thể còn chấp nhận vài phút),
            // nhưng khả năng cao sẽ 401.
        }

        if (cred.getCookie() == null || cred.getCookie().isBlank()) {
            log.warn("[GrabAuth] Credential GRAB_FOOD chưa có cookie.");
            return Optional.empty();
        }
        return Optional.of(cred.getCookie());
    }

    /**
     * Lưu/cập nhật cookie (admin dán tay hoặc auto-login sinh ra).
     * Tự decode lại hạn JWT.
     */
    @Transactional
    public PlatformCredential updateCookie(AppPlatform platform, String cookie) {
        PlatformCredential cred = credentialRepo.findByPlatform(platform)
                .orElseGet(() -> PlatformCredential.builder()
                        .platform(platform)
                        .enabled(true)
                        .build());
        cred.setCookie(cookie);
        cred.setTokenExpiresAt(parseJwtExpiry(cookie).orElse(null));
        if (cred.getEnabled() == null) cred.setEnabled(true);
        PlatformCredential saved = credentialRepo.save(cred);
        log.info("[GrabAuth] Đã cập nhật cookie {} — hạn JWT: {}",
                platform, saved.getTokenExpiresAt());
        return saved;
    }

    /** Cập nhật account/password/loginUrl để phục vụ auto-login sau này. */
    @Transactional
    public PlatformCredential updateLoginInfo(AppPlatform platform, String username,
                                              String password, String loginUrl) {
        PlatformCredential cred = credentialRepo.findByPlatform(platform)
                .orElseGet(() -> PlatformCredential.builder()
                        .platform(platform)
                        .enabled(true)
                        .build());
        if (username != null) cred.setUsername(username);
        if (password != null) cred.setPassword(password);
        if (loginUrl != null) cred.setLoginUrl(loginUrl);
        return credentialRepo.save(cred);
    }

    /**
     * Khung auto-login. CHƯA BẬT vì chưa biết request login thực tế của Grab
     * (cổng merchant.grab.com thường có OTP/captcha/device-check).
     *
     * Khi có đủ thông tin (URL, method, body, cách Grab trả token/Set-Cookie),
     * hiện thực tại đây: gọi login bằng cred.getUsername()/getPassword()/getLoginUrl(),
     * ghép chuỗi cookie mới rồi trả về. Trả Optional.empty() nếu chưa cấu hình được.
     */
    private Optional<String> attemptLogin(PlatformCredential cred) {
//        // 2026-12-18: đã hiện thực bằng headless browser (Playwright) — xem
//        //   GrabCookieRefreshService. Chỉ chạy khi bật cấu hình auto-login để
//        //   tránh khởi động trình duyệt ngoài ý muốn trong luồng fetch đơn.
//        if (!externalProps.getGrab().getAutoLogin().isEnabled()) {
//            log.debug("[GrabAuth] auto-login đang tắt — bỏ qua.");
//            return Optional.empty();
//        }
//        if (cred.getUsername() == null || cred.getPassword() == null) {
//            return Optional.empty();
//        }
//        return cookieRefresh.refreshCookie(cred);

        return Optional.empty();
    }

    /**
     * Decode phần payload của JWT trong cookie để lấy "exp" (giây) → millis.
     */
    public Optional<Long> parseJwtExpiry(String cookie) {
        if (cookie == null) return Optional.empty();
        Matcher m = JWT_COOKIE.matcher(cookie);
        if (!m.find()) return Optional.empty();
        String jwt = m.group(1);
        String[] parts = jwt.split("\\.");
        if (parts.length < 2) return Optional.empty();
        try {
            byte[] payload = Base64.getUrlDecoder().decode(parts[1]);
            JsonNode node = mapper.readTree(new String(payload, StandardCharsets.UTF_8));
            JsonNode exp = node.get("exp");
            if (exp != null && exp.isNumber()) {
                return Optional.of(exp.asLong() * 1000L);
            }
        } catch (Exception e) {
            log.debug("[GrabAuth] Không decode được JWT exp: {}", e.getMessage());
        }
        return Optional.empty();
    }
}
