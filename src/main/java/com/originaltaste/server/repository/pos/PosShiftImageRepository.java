// src/main/java/com/nhatnam/server/repository/pos/PosShiftImageRepository.java
package com.originaltaste.server.repository.pos;

import com.originaltaste.server.entity.pos.PosShiftImage;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PosShiftImageRepository extends JpaRepository<PosShiftImage, Long> {
}