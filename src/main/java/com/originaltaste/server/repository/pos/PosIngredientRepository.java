package com.originaltaste.server.repository.pos;

import com.originaltaste.server.entity.pos.PosIngredient;
import com.originaltaste.server.enumtype.IngredientType;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface PosIngredientRepository extends JpaRepository<PosIngredient, Long> {

    /** Dùng trong PosService — lọc theo store */
    List<PosIngredient> findByStoreIdAndIsActiveTrueOrderByDisplayOrderAscNameAsc(Long storeId);

    List<PosIngredient> findByStoreIdAndIsActive(Long storeId, boolean isActive);

    List<PosIngredient> findByStoreId(Long storeId);

    List<PosIngredient> findByStoreIdAndIngredientTypeAndIsActiveTrue(
            Long storeId, IngredientType ingredientType);

    boolean existsBySkuIgnoreCaseAndStoreIdAndIsActiveTrue(String sku, Long storeId);

    boolean existsBySkuIgnoreCaseAndStoreIdAndIdNotAndIsActiveTrue(String sku, Long storeId, Long id);
}
