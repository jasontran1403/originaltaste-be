package com.originaltaste.server.repository.pos;

import com.originaltaste.server.entity.pos.PosCategory;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface PosCategoryRepository extends JpaRepository<PosCategory, Long> {
    /** Lấy tất cả category active của store, sort theo displayOrder */
    List<PosCategory> findByStoreIdAndIsActiveTrueOrderByDisplayOrderAsc(Long storeId);

    /** Dùng cho PosMenuSyncService — lấy tất cả category của store (kể cả inactive). */
    List<PosCategory> findByStoreId(Long storeId);
}