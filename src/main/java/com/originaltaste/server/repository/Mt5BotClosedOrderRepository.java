package com.originaltaste.server.repository;

import com.originaltaste.server.entity.Mt5BotClosedOrderEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface Mt5BotClosedOrderRepository extends JpaRepository<Mt5BotClosedOrderEntity, Long> {

    Optional<Mt5BotClosedOrderEntity> findTopByAccountIdOrderByTicketDesc(Long accountId);

    List<Mt5BotClosedOrderEntity> findByAccountIdAndCloseTimeBetweenOrderByCloseTimeDesc(
            Long accountId, LocalDateTime from, LocalDateTime to);

    boolean existsByAccountIdAndTicket(Long accountId, Long ticket);

    /**
     * MAX(close_time) cho 1 account — dùng làm watermark trả về cho EA.
     * Bot filter deal theo close_time (không theo pos_id) → tránh miss lệnh
     * khi pos_id không monotonic theo thời gian đóng (Exness shared pool).
     */
    @Query("SELECT MAX(c.closeTime) FROM Mt5BotClosedOrderEntity c WHERE c.accountId = :accountId")
    LocalDateTime findMaxCloseTimeByAccountId(@Param("accountId") Long accountId);
}