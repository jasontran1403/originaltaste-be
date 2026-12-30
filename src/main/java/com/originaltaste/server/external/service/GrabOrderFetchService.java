package com.originaltaste.server.external.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.originaltaste.server.enumtype.AppPlatform;
import com.originaltaste.server.external.config.ExternalOrderProperties;
import com.originaltaste.server.external.entity.ExternalOrder;
import com.originaltaste.server.external.repository.ExternalOrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

/**
 * Cron fetch đơn GrabFood.
 *
 * Mỗi {@code pollIntervalMs}:
 *   1. Lấy cookie hợp lệ (GrabAuthService).
 *   2. GET pagination đơn trong NGÀY HÔM NAY (giờ VN).
 *   3. Với mỗi ID chưa có trong DB:
 *        - Lần chạy đầu + seedOnFirstRun → lưu tối giản, posProcessed=true (ẩn), KHÔNG fetch chi tiết.
 *        - Bình thường → fetch chi tiết /orders/{id} → lưu, posProcessed=false → đẩy WS lên POS.
 *
 * Đơn đã có trong DB → bỏ qua (idempotent, không fetch lại chi tiết).
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class GrabOrderFetchService {

    private final ExternalOrderProperties props;
    private final GrabAuthService grabAuth;
    private final ExternalOrderRepository repo;
    private final ExternalOrderService externalOrderService;
    private final RestTemplate restTemplate;
    private final ObjectMapper mapper;

    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final AppPlatform PLATFORM = AppPlatform.GRAB_FOOD;

    /** Chống chạy chồng khi 1 lượt poll kéo dài > interval. */
    private volatile boolean running = false;

//    @Scheduled(fixedDelayString = "${pos.external-order.poll-interval-ms:60000}",
//            initialDelay = 15_000L)
    public void poll() {
        if (!props.isEnabled() || !props.getGrab().isEnabled()) return;
        if (!withinActiveHours()) return;   // chỉ chạy trong khung giờ (mặc định 8:00–23:00)
        if (running) {
            return;
        }
        running = true;
        try {
            runOnce();
        } catch (Exception e) {
        } finally {
            running = false;
        }
    }

    void runOnce() {
        Optional<String> cookieOpt = grabAuth.getValidCookie();
        if (cookieOpt.isEmpty()) return;
        String cookie = cookieOpt.get();

        JsonNode statements = fetchPagination(cookie);
        if (statements == null || !statements.isArray() || statements.isEmpty()) {
            return;
        }

        boolean firstRun = repo.countByPlatform(PLATFORM) == 0;
        boolean seed = firstRun && props.isSeedOnFirstRun();
        if (seed) {
        }

        int added = 0, pushed = 0;
        for (JsonNode st : statements) {
            String externalId = text(st, "ID");
            if (externalId == null || externalId.isBlank()) continue;
            if (repo.existsByPlatformAndExternalId(PLATFORM, externalId)) continue;

            try {
                if (seed) {
                    saveSeed(st, externalId);
                    added++;
                } else {
                    ExternalOrder saved = fetchAndSaveDetail(cookie, st, externalId);
                    if (saved != null) {
                        added++;
                        externalOrderService.broadcastNewOrder(saved);
                        pushed++;
                    }
                }
            } catch (Exception e) {
                log.warn("[GrabFetch] Lỗi xử lý đơn {}: {}", externalId, e.getMessage());
            }
        }

        if (added > 0) {
            // Đồng bộ lại badge cho các máy POS (kể cả khi chỉ seed).
            externalOrderService.broadcastCounts();
        }
    }

    /** Chỉ chạy trong khung giờ cấu hình (giờ VN). Mặc định [8, 23) → 8:00–22:59. */
    private boolean withinActiveHours() {
        int hour = LocalTime.now(VN).getHour();
        int start = props.getActiveStartHour();
        int end = props.getActiveEndHour();
        return hour >= start && hour < end;
    }

    // ── HTTP ─────────────────────────────────────────────────────

    private JsonNode fetchPagination(String cookie) {
        LocalDate today = LocalDate.now(VN);
        // Encode CHÍNH XÁC 1 lần: ":" → %3A, "+" → %2B (giống URL chạy được của Grab).
        // startTime/endTime = 00:00:00 / 23:59:59 của NGÀY HÔM NAY theo giờ VN (+07:00).
        String start = URLEncoder.encode(today.format(DAY) + "T00:00:00+07:00", StandardCharsets.UTF_8);
        String end   = URLEncoder.encode(today.format(DAY) + "T23:59:59+07:00", StandardCharsets.UTF_8);

        // Tự ghép query (đã encode) rồi truyền URI → RestTemplate KHÔNG encode lại
        // (truyền String sẽ bị encode lần 2 → %3A thành %253A → Grab báo "startTime is invalid").
        String raw = props.getGrab().getPaginationUrl()
                + "?states="
                + "&startTime=" + start
                + "&endTime=" + end
                + "&pageIndex=0"
                + "&pageSize=" + props.getGrab().getPageSize();
        URI url = URI.create(raw);

        try {
            ResponseEntity<String> res = restTemplate.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(headers(cookie)), String.class);
            JsonNode root = mapper.readTree(res.getBody());
            return root.get("statements");
        } catch (org.springframework.web.client.HttpStatusCodeException e) {

            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Fetch chi tiết đơn + lưu (posProcessed=false). */
    private ExternalOrder fetchAndSaveDetail(String cookie, JsonNode listNode, String externalId) {
        String url = props.getGrab().getDetailUrl() + externalId;
        JsonNode detail;
        try {
            ResponseEntity<String> res = restTemplate.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(headers(cookie)), String.class);
            detail = mapper.readTree(res.getBody());
        } catch (Exception e) {
            return null;
        }

        ExternalOrder o = baseFromList(listNode, externalId);
        o.setServerProcessed(true);
        o.setPosProcessed(false);
        o.setRawDetail(safeJson(detail));
        enrichFromDetail(o, detail);
        return repo.save(o);
    }

    /** Seed đơn cũ: chỉ lưu tối giản từ list, đánh dấu đã xử lý (ẩn). */
    private void saveSeed(JsonNode listNode, String externalId) {
        ExternalOrder o = baseFromList(listNode, externalId);
        o.setServerProcessed(true);
        o.setPosProcessed(true);
        o.setPosProcessedAt(System.currentTimeMillis());
        repo.save(o);
    }

    // ── Mapping ──────────────────────────────────────────────────

    private ExternalOrder baseFromList(JsonNode st, String externalId) {
        return ExternalOrder.builder()
                .platform(PLATFORM)
                .externalId(externalId)
                .displayId(text(st, "displayID"))
                .bookingCode(text(st, "bookingCode"))
                .deliveryStatus(text(st, "deliveryStatus"))
                .priceDisplay(text(st, "priceDisplay"))
                .earningsAmount(longVal(st, "orderEarningsInMinorUnit"))
                .externalCreatedAt(parseIso(text(st, "createdAt")))
                .storeId(props.getGrab().getSourceStoreId())
                .rawList(safeJson(st))
                .build();
    }

    /** Lấy thêm tên khách + số món từ JSON chi tiết. */
    private void enrichFromDetail(ExternalOrder o, JsonNode detail) {
        if (detail == null) return;
        JsonNode order = detail.get("order");
        if (order == null) return;

        JsonNode eater = order.get("eater");
        if (eater != null) {
            String name = text(eater, "name");
            if (name != null) o.setCustomerName(name);
        }
        JsonNode itemInfo = order.get("itemInfo");
        if (itemInfo != null) {
            Integer count = intVal(itemInfo, "count");
            if (count != null) o.setItemCount(count);
        }
        // Ưu tiên trạng thái "state" ở chi tiết nếu có.
        String state = text(order, "state");
        if (state != null && !state.isBlank()) o.setDeliveryStatus(state);
    }

    // ── Helpers ──────────────────────────────────────────────────

    private HttpHeaders headers(String cookie) {
        HttpHeaders h = new HttpHeaders();
        h.set(HttpHeaders.COOKIE, cookie);
        h.set(HttpHeaders.ACCEPT, "application/json");
        h.set(HttpHeaders.USER_AGENT,
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/124.0 Safari/537.36");
        return h;
    }

    private String safeJson(JsonNode n) {
        try { return n == null ? null : mapper.writeValueAsString(n); }
        catch (Exception e) { return null; }
    }

    private static String text(JsonNode n, String field) {
        if (n == null) return null;
        JsonNode v = n.get(field);
        return (v == null || v.isNull()) ? null : v.asText();
    }

    private static Long longVal(JsonNode n, String field) {
        if (n == null) return null;
        JsonNode v = n.get(field);
        return (v == null || v.isNull() || !v.isNumber()) ? null : v.asLong();
    }

    private static Integer intVal(JsonNode n, String field) {
        if (n == null) return null;
        JsonNode v = n.get(field);
        return (v == null || v.isNull() || !v.isNumber()) ? null : v.asInt();
    }

    /** ISO-8601 (vd "2026-11-16T10:48:50Z") → epoch millis. */
    private static Long parseIso(String iso) {
        if (iso == null || iso.isBlank()) return null;
        try { return java.time.Instant.parse(iso).toEpochMilli(); }
        catch (Exception e) {
            try { return java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli(); }
            catch (Exception ex) { return null; }
        }
    }

    private static String trim(String s) {
        if (s == null) return "";
        return s.length() <= 300 ? s : s.substring(0, 300) + "…";
    }
}
