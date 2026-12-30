package com.originaltaste.server.external.service;

import com.originaltaste.server.enumtype.AppPlatform;
import com.originaltaste.server.external.dto.ExternalOrderDto;
import com.originaltaste.server.external.dto.ExternalOrderWsMessage;
import com.originaltaste.server.external.entity.ExternalOrder;
import com.originaltaste.server.external.repository.ExternalOrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Nghiệp vụ chung quanh ExternalOrder: list / counts / đánh dấu đã xử lý,
 * và broadcast WebSocket cho mọi máy POS đang kết nối.
 *
 * Topic: /topic/pos/external-orders
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class ExternalOrderService {

    public static final String TOPIC = "/topic/pos/external-orders";

    private final ExternalOrderRepository repo;
    private final SimpMessagingTemplate ws;

    // ── Query ────────────────────────────────────────────────────

    /** Đơn chờ xử lý của 1 sàn (đã fetch chi tiết, chưa bấm Xử lý). */
    public List<ExternalOrderDto> listPending(AppPlatform platform) {
        return repo.findByPlatformAndPosProcessedFalseOrderByExternalCreatedAtDesc(platform)
                .stream().map(ExternalOrderDto::of).toList();
    }

    /** platform → số đơn chờ xử lý (badge). */
    public Map<String, Long> counts() {
        Map<String, Long> m = new LinkedHashMap<>();
        for (AppPlatform p : AppPlatform.values()) {
            m.put(p.name(), repo.countByPlatformAndPosProcessedFalse(p));
        }
        return m;
    }

    public ExternalOrder getById(Long id) {
        return repo.findById(id)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy đơn sàn #" + id));
    }

    /** JSON chi tiết gốc của đơn (từ /orders/{id} phía sàn). */
    public String rawDetail(Long id) {
        return getById(id).getRawDetail();
    }

    // ── Xử lý đơn ────────────────────────────────────────────────

    /**
     * Đánh dấu đơn đã "xử lý thêm" (nhân viên bấm Xử lý ở POS).
     * → posProcessed=true, ẩn khỏi mọi máy POS, giảm badge.
     */
    @Transactional
    public ExternalOrderDto markHandled(Long id) {
        ExternalOrder o = getById(id);
        if (!Boolean.TRUE.equals(o.getPosProcessed())) {
            o.setPosProcessed(true);
            o.setPosProcessedAt(System.currentTimeMillis());
            repo.save(o);
            log.info("[ExternalOrder] Đã xử lý đơn {} ({} / {})",
                    o.getDisplayId(), o.getPlatform(), o.getExternalId());
        }
        ExternalOrderDto dto = ExternalOrderDto.of(o);
        broadcastHandled(dto);
        return dto;
    }

    // ── Broadcast ────────────────────────────────────────────────

    public void broadcastNewOrder(ExternalOrder o) {
        ws.convertAndSend(TOPIC, ExternalOrderWsMessage.builder()
                .type(ExternalOrderWsMessage.Type.NEW_ORDER)
                .order(ExternalOrderDto.of(o))
                .counts(counts())
                .time(System.currentTimeMillis())
                .build());
    }

    public void broadcastHandled(ExternalOrderDto dto) {
        ws.convertAndSend(TOPIC, ExternalOrderWsMessage.builder()
                .type(ExternalOrderWsMessage.Type.HANDLED)
                .order(dto)
                .counts(counts())
                .time(System.currentTimeMillis())
                .build());
    }

    public void broadcastCounts() {
        ws.convertAndSend(TOPIC, ExternalOrderWsMessage.builder()
                .type(ExternalOrderWsMessage.Type.COUNTS)
                .counts(counts())
                .time(System.currentTimeMillis())
                .build());
    }
}
