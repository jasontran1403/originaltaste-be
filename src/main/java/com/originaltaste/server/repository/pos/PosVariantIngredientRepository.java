package com.originaltaste.server.repository.pos;
import com.originaltaste.server.entity.pos.PosVariant;
import com.originaltaste.server.entity.pos.PosVariantIngredient;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;

import java.util.List;

public interface PosVariantIngredientRepository extends JpaRepository<PosVariantIngredient, Long> {
    List<PosVariantIngredient> findByVariant(PosVariant variant);

    void deleteByIngredientId(Long ingredientId);

    @Modifying
    void deleteByVariant(PosVariant variant);

    List<PosVariantIngredient> findByIngredientId(Long ingredientId);
    int countByVariant(PosVariant variant);                           // đếm sau khi xóa

    // ─── Phase 6: template refs ───
    boolean existsByTemplate_Id(Long templateId);
    List<PosVariantIngredient> findByTemplate_Id(Long templateId);
}