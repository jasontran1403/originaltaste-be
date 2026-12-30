package com.originaltaste.server.external.dto;

import lombok.Builder;
import lombok.Data;

import java.util.Map;

/**
 * Payload gửi qua WebSocket tới /topic/pos/external-orders.
 *
 * type:
 *   NEW_ORDER → có đơn mới (kèm order); POS thêm vào list + tăng badge.
 *   HANDLED   → 1 đơn đã được xử lý (kèm order); POS gỡ khỏi list + giảm badge.
 *   COUNTS    → đồng bộ lại số badge từng sàn (kèm counts).
 */
@Data
@Builder
public class ExternalOrderWsMessage {

    public enum Type { NEW_ORDER, HANDLED, COUNTS }

    private Type type;
    private ExternalOrderDto order;
    /** platform(name) → số đơn chờ xử lý. */
    private Map<String, Long> counts;
    private long time;
}
