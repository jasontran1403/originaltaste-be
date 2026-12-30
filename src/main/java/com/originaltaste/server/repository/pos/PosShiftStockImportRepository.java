package com.originaltaste.server.repository.pos;

import com.originaltaste.server.entity.pos.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface PosShiftStockImportRepository extends JpaRepository<PosShiftStockImport, Long> {

    List<PosShiftStockImport> findByShift(PosShift shift);

    List<PosShiftStockImport> findByShift_IdOrderByImportedAtDesc(Long shiftId);

    @Query("SELECT i.ingredientId, COALESCE(SUM(i.packQty), 0) " +
            "FROM PosShiftStockImport i " +
            "WHERE i.shift.id = :shiftId " +
            "GROUP BY i.ingredientId")
    List<Object[]> sumPackQtyByShiftId(@Param("shiftId") Long shiftId);

    // ═══════════════════════════════════════════════════════════════
    // Phase 6.2 — Hỗ trợ xóa stock import (Feature 3)
    // ═══════════════════════════════════════════════════════════════

    /** Tìm tất cả record cùng 1 batch (same shift + same timestamp). */
    List<PosShiftStockImport> findByShift_IdAndImportedAt(Long shiftId, Long importedAt);

    /** Verify record thuộc đúng shift trước khi xóa (chống bypass qua id ca khác). */
    boolean existsByIdAndShift_Id(Long id, Long shiftId);
}
