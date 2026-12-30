package com.originaltaste.server.repository.pos;

import com.originaltaste.server.entity.pos.PosShift;
import com.originaltaste.server.entity.pos.PosShiftCloseInventory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface PosShiftCloseInventoryRepository
        extends JpaRepository<PosShiftCloseInventory, Long> {

    List<PosShiftCloseInventory> findByShift(PosShift shift);

    /** Chỉ lấy row đang hiệu lực (chưa bị thay thế bởi lần kết ca sau). */
    @Query("SELECT i FROM PosShiftCloseInventory i " +
            "WHERE i.shift = :shift AND i.isSuperseded = false")
    List<PosShiftCloseInventory> findActiveByShift(@Param("shift") PosShift shift);

    @Query("SELECT i FROM PosShiftCloseInventory i " +
            "WHERE i.shift.id = :shiftId AND i.ingredientId = :ingredientId " +
            "AND i.isSuperseded = false")
    Optional<PosShiftCloseInventory> findByShiftAndIngredient_Id(
            @Param("shiftId") Long shiftId,
            @Param("ingredientId") Long ingredientId);

    @Modifying
    @Query("UPDATE PosShiftCloseInventory i " +
            "SET i.isSuperseded = true, i.supersededAt = :ts " +
            "WHERE i.shift.id = :shiftId AND i.isSuperseded = false")
    int markSuperseded(@Param("shiftId") Long shiftId, @Param("ts") Long ts);
}