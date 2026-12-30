package com.originaltaste.server.external.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.originaltaste.server.dto.response.ApiResponse;
import com.originaltaste.server.enumtype.AppPlatform;
import com.originaltaste.server.external.dto.CredentialUpdateRequest;
import com.originaltaste.server.external.dto.ExternalOrderDto;
import com.originaltaste.server.external.entity.PlatformCredential;
import com.originaltaste.server.external.repository.PlatformCredentialRepository;
import com.originaltaste.server.external.service.ExternalOrderService;
import com.originaltaste.server.external.service.GrabAuthService;
//import com.nhatnam.server.external.service.GrabCookieScheduler;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST cho đơn sàn (Grab/Shopee) — base: /api/pos/external-orders
 *
 * POS app khi vừa mở:
 *   GET /counts                 → badge từng sàn
 *   GET /?platform=GRAB_FOOD    → list đơn chờ xử lý
 *   GET /{id}/detail            → JSON chi tiết đơn
 *   POST /{id}/handle           → đánh dấu đã xử lý (fallback cho WS)
 *
 * Quản trị cookie:
 *   PUT /credential/{platform}          → cập nhật cookie (+ thông tin login)
 *   GET /credential/{platform}/status   → trạng thái/hạn cookie
 */
@RestController
@RequestMapping("/api/pos/external-orders")
@RequiredArgsConstructor
@Log4j2
public class ExternalOrderController {

    private final ExternalOrderService externalOrderService;
    private final GrabAuthService grabAuth;
//    private final GrabCookieScheduler grabCookieScheduler;
    private final PlatformCredentialRepository credentialRepo;
    private final ObjectMapper mapper;

    @GetMapping("/counts")
    public ResponseEntity<ApiResponse<Map<String, Long>>> counts() {
        return ResponseEntity.ok(ApiResponse.success(externalOrderService.counts(), "OK"));
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<ExternalOrderDto>>> list(
            @RequestParam(defaultValue = "GRAB_FOOD") String platform) {
        AppPlatform p = parsePlatform(platform);
        return ResponseEntity.ok(ApiResponse.success(
                externalOrderService.listPending(p), "OK"));
    }

    @GetMapping("/{id}/detail")
    public ResponseEntity<ApiResponse<JsonNode>> detail(@PathVariable Long id) {
        try {
            String raw = externalOrderService.rawDetail(id);
            JsonNode node = (raw == null) ? null : mapper.readTree(raw);
            return ResponseEntity.ok(ApiResponse.success(node, "OK"));
        } catch (Exception e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    @PostMapping("/{id}/handle")
    public ResponseEntity<ApiResponse<ExternalOrderDto>> handle(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(ApiResponse.success(
                    externalOrderService.markHandled(id), "Đã xử lý đơn"));
        } catch (Exception e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    // ── Credential ───────────────────────────────────────────────

    @PutMapping("/credential/{platform}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> updateCredential(
            @PathVariable String platform,
            @RequestBody CredentialUpdateRequest req) {
        try {
            AppPlatform p = parsePlatform(platform);
            if (req.getUsername() != null || req.getPassword() != null || req.getLoginUrl() != null) {
                grabAuth.updateLoginInfo(p, req.getUsername(), req.getPassword(), req.getLoginUrl());
            }
            if (req.getCookie() != null && !req.getCookie().isBlank()) {
                grabAuth.updateCookie(p, req.getCookie());
            }
            return ResponseEntity.ok(ApiResponse.success(
                    credentialStatus(p), "Đã cập nhật credential " + p));
        } catch (Exception e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    /**
     * 2026-12-18: Chạy TAY việc tự lấy cookie Grab (không cần chờ 02:00) — để test.
     *   POST /api/pos/external-orders/credential/GRAB_FOOD/auto-login
     */
//    @PostMapping("/credential/{platform}/auto-login")
//    public ResponseEntity<ApiResponse<Map<String, Object>>> runAutoLogin(
//            @PathVariable String platform) {
//        try {
//            AppPlatform p = parsePlatform(platform);
//            if (p != AppPlatform.GRAB_FOOD) {
//                return ResponseEntity.ok(ApiResponse.error(400, "Chỉ hỗ trợ auto-login cho GRAB_FOOD."));
//            }
//            boolean ok = grabCookieScheduler.runRefresh();
//            Map<String, Object> out = credentialStatus(p);
//            out.put("autoLoginOk", ok);
//            String reason = grabCookieScheduler.lastAutoLoginError();
//            if (!ok && reason != null) out.put("autoLoginError", reason);
//            return ResponseEntity.ok(ApiResponse.success(out,
//                    ok ? "Đã tự lấy cookie Grab thành công."
//                       : ("Auto-login thất bại" + (reason != null ? ": " + reason : " — xem log/Telegram."))));
//        } catch (Exception e) {
//            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
//        }
//    }

    @GetMapping("/credential/{platform}/status")
    public ResponseEntity<ApiResponse<Map<String, Object>>> credentialStatus(
            @PathVariable String platform) {
        try {
            return ResponseEntity.ok(ApiResponse.success(
                    credentialStatus(parsePlatform(platform)), "OK"));
        } catch (Exception e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    private Map<String, Object> credentialStatus(AppPlatform p) {
        Map<String, Object> m = new LinkedHashMap<>();
        PlatformCredential c = credentialRepo.findByPlatform(p).orElse(null);
        boolean hasCookie = c != null && c.getCookie() != null && !c.getCookie().isBlank();
        Long exp = c != null ? c.getTokenExpiresAt() : null;
        m.put("platform", p.name());
        m.put("hasCookie", hasCookie);
        m.put("cookie", c != null ? c.getCookie() : null);
        m.put("tokenExpiresAt", exp);
        m.put("expired", exp != null && System.currentTimeMillis() >= exp);
        m.put("enabled", c != null && Boolean.TRUE.equals(c.getEnabled()));
        m.put("hasLoginInfo", c != null && c.getUsername() != null && c.getLoginUrl() != null);
        m.put("updatedAt", c != null ? c.getUpdatedAt() : null);
        return m;
    }

    private AppPlatform parsePlatform(String platform) {
        try {
            return AppPlatform.valueOf(platform.toUpperCase());
        } catch (Exception e) {
            throw new RuntimeException("Sàn không hợp lệ: " + platform);
        }
    }
}
