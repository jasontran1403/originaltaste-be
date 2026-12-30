package com.originaltaste.server.external.controller;

import com.originaltaste.server.external.service.ExternalOrderService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.stereotype.Controller;

/**
 * Nhận lệnh qua WebSocket từ pos_screen.
 *
 * Client gửi tới: /app/pos/external-order/handle  với body { "id": 123 }
 *   → đánh dấu đơn đã xử lý. markHandled() tự broadcast HANDLED + badge mới
 *     tới /topic/pos/external-orders cho mọi máy POS.
 */
@Controller
@RequiredArgsConstructor
@Log4j2
public class ExternalOrderWsController {

    private final ExternalOrderService externalOrderService;

    @MessageMapping("/pos/external-order/handle")
    public void handle(HandleRequest req) {
        if (req == null || req.getId() == null) {
            log.warn("[ExternalOrderWS] handle thiếu id");
            return;
        }
        try {
            externalOrderService.markHandled(req.getId());
        } catch (Exception e) {
            log.warn("[ExternalOrderWS] handle lỗi id={}: {}", req.getId(), e.getMessage());
        }
    }

    @Data
    public static class HandleRequest {
        private Long id;
    }
}
