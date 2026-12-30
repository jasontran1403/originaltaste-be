package com.originaltaste.server.repository.pos;
import com.originaltaste.server.entity.pos.PosShift;
import com.originaltaste.server.entity.pos.PosShiftDenomination;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
public interface PosShiftDenominationRepository extends JpaRepository<PosShiftDenomination, Long> {
    List<PosShiftDenomination> findByShift(PosShift shift);
}