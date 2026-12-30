package com.originaltaste.server.external.dto;

import com.originaltaste.server.external.entity.ExternalOrder;
import lombok.Builder;
import lombok.Data;

/**
 * Tóm tắt 1 đơn sàn — dùng cho list, badge và payload WS.
 * Không kèm rawDetail để nhẹ; chi tiết lấy qua endpoint riêng.
 */
@Data
@Builder
public class ExternalOrderDto {
    private Long id;
    private String platform;
    private String externalId;
    private String displayId;
    private String bookingCode;
    private String deliveryStatus;
    private String priceDisplay;
    private Long earningsAmount;
    private String customerName;
    private Integer itemCount;
    private Long externalCreatedAt;
    private Boolean posProcessed;

    public static ExternalOrderDto of(ExternalOrder o) {
        return ExternalOrderDto.builder()
                .id(o.getId())
                .platform(o.getPlatform().name())
                .externalId(o.getExternalId())
                .displayId(o.getDisplayId())
                .bookingCode(o.getBookingCode())
                .deliveryStatus(o.getDeliveryStatus())
                .priceDisplay(o.getPriceDisplay())
                .earningsAmount(o.getEarningsAmount())
                .customerName(o.getCustomerName())
                .itemCount(o.getItemCount())
                .externalCreatedAt(o.getExternalCreatedAt())
                .posProcessed(o.getPosProcessed())
                .build();
    }
}
