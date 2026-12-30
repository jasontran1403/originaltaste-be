package com.originaltaste.server.repository;

import com.originaltaste.server.entity.InvoiceIssueTask;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface InvoiceIssueTaskRepository extends JpaRepository<InvoiceIssueTask, Long> {

    /** Thời điểm eligible_at MAX của các job PENDING. Dùng để nối chuỗi 2 phút. */
    @Query("SELECT MAX(t.eligibleAt) FROM InvoiceIssueTask t WHERE t.status = 'PENDING'")
    Optional<Long> findMaxPendingEligibleAt();

    /**
     * Lấy job PENDING có eligibleAt <= now, cũ nhất trước. Limit 1 trong DB
     * bằng Pageable nhưng JPA vẫn trả list — caller chỉ lấy đầu tiên.
     */
    @Query("SELECT t FROM InvoiceIssueTask t WHERE t.status = 'PENDING' "
            + "AND t.eligibleAt <= :now ORDER BY t.eligibleAt ASC, t.id ASC")
    List<InvoiceIssueTask> findDueForProcessing(@Param("now") long now,
                                                org.springframework.data.domain.Pageable pageable);

    /**
     * Atomic claim: chuyển 1 record PENDING sang PROCESSING theo id.
     * @return số dòng update (0 = bị task khác claim trước, 1 = claim OK).
     */
    @Modifying
    @Query("UPDATE InvoiceIssueTask t SET t.status = 'PROCESSING', "
            + "t.startedAt = :now, t.updatedAt = :now, t.attemptCount = t.attemptCount + 1 "
            + "WHERE t.id = :id AND t.status = 'PENDING'")
    int claim(@Param("id") Long id, @Param("now") long now);

    /** Tìm task theo copyOrderId còn mở (chống enqueue trùng). */
    Optional<InvoiceIssueTask> findFirstByCopyOrderIdAndStatusIn(Long copyOrderId, List<String> statuses);

    /** 2026-12-30 (Phase #4) — các task của 1 đơn theo trạng thái (để hủy khi xóa đơn). */
    List<InvoiceIssueTask> findByCopyOrderIdAndStatusIn(Long copyOrderId, List<String> statuses);

    /** Đếm task PENDING (debug / monitor). */
    long countByStatus(String status);

    /**
     * 2026-12-30 (Phase #3) — Danh sách pool đang chờ phát hành, sắp theo thời
     * gian phát hành dự kiến (eligibleAt) tăng dần. Gồm cả PROCESSING (đang
     * phát hành) để UI thấy đơn sắp bị bỏ ra.
     */
    List<InvoiceIssueTask> findAllByStatusInOrderByEligibleAtAscIdAsc(List<String> statuses);
}
