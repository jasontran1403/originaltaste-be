package com.originaltaste.server.repository.pos;

import com.originaltaste.server.entity.pos.PosShift;
import com.originaltaste.server.entity.pos.PosShiftCloseDenomination;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface PosShiftCloseDenominationRepository
        extends JpaRepository<PosShiftCloseDenomination, Long> {

    List<PosShiftCloseDenomination> findByShift(PosShift shift);

    /** Chỉ lấy row đang hiệu lực (chưa bị thay thế bởi lần kết ca sau). */
    @Query("SELECT d FROM PosShiftCloseDenomination d " +
            "WHERE d.shift = :shift AND d.isSuperseded = false")
    List<PosShiftCloseDenomination> findActiveByShift(@Param("shift") PosShift shift);

    @Modifying
    @Query("UPDATE PosShiftCloseDenomination d " +
            "SET d.isSuperseded = true, d.supersededAt = :ts " +
            "WHERE d.shift.id = :shiftId AND d.isSuperseded = false")
    int markSuperseded(@Param("shiftId") Long shiftId, @Param("ts") Long ts);
}