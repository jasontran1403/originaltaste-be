package com.originaltaste.server.external.repository;

import com.originaltaste.server.enumtype.AppPlatform;
import com.originaltaste.server.external.entity.ExternalOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ExternalOrderRepository extends JpaRepository<ExternalOrder, Long> {

    boolean existsByPlatformAndExternalId(AppPlatform platform, String externalId);

    Optional<ExternalOrder> findByPlatformAndExternalId(AppPlatform platform, String externalId);

    long countByPlatform(AppPlatform platform);

    /** Số đơn chờ xử lý của 1 sàn (đã fetch chi tiết, chưa bấm Xử lý). */
    long countByPlatformAndPosProcessedFalse(AppPlatform platform);

    /** Danh sách đơn chờ xử lý của 1 sàn, mới nhất trước. */
    List<ExternalOrder> findByPlatformAndPosProcessedFalseOrderByExternalCreatedAtDesc(AppPlatform platform);

    /** Tất cả đơn chờ xử lý (mọi sàn) — dùng để tính badge khi POS vừa kết nối. */
    List<ExternalOrder> findByPosProcessedFalseOrderByExternalCreatedAtDesc();

    /**
     * Đơn của 1 sàn theo store trong khoảng thời gian đặt (externalCreatedAt).
     * Dùng cho đối chiếu kết ca (báo Telegram đơn Grab chưa tạo đơn POS).
     */
    List<ExternalOrder> findByStoreIdAndPlatformAndExternalCreatedAtBetweenOrderByExternalCreatedAtDesc(
            Long storeId, AppPlatform platform, Long fromTs, Long toTs);
}
