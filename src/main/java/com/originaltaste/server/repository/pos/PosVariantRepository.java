package com.originaltaste.server.repository.pos;
import com.originaltaste.server.entity.pos.PosProduct;
import com.originaltaste.server.entity.pos.PosVariant;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PosVariantRepository extends JpaRepository<PosVariant, Long> {
    List<PosVariant> findByProductAndIsActiveTrueOrderByDisplayOrderAsc(PosProduct product);

    /** Dùng cho PosMenuSyncService — lấy tất cả variant của product (kể cả inactive). */
    List<PosVariant> findByProduct(PosProduct product);
}