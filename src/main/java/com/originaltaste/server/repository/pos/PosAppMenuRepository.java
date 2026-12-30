package com.originaltaste.server.repository.pos;
import com.originaltaste.server.entity.pos.PosAppMenu;
import com.originaltaste.server.entity.pos.PosProduct;
import com.originaltaste.server.enumtype.AppPlatform;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
public interface PosAppMenuRepository extends JpaRepository<PosAppMenu, Long> {
    Optional<PosAppMenu> findByProductAndPlatform(PosProduct product, AppPlatform platform);

    /** Dùng cho PosMenuSyncService — lấy tất cả app menu của product. */
    List<PosAppMenu> findByProduct(PosProduct product);
}