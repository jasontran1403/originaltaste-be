package com.originaltaste.server.repository.pos;

import com.originaltaste.server.entity.pos.ComboLineTemplate;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ComboLineTemplateRepository extends JpaRepository<ComboLineTemplate, Long> {
    // Legacy (không scope store) — giữ để backward compat, không nên gọi mới
    List<ComboLineTemplate> findAllByIsActiveTrueOrderByNameAsc();
    List<ComboLineTemplate> findAllByOrderByIsActiveDescNameAsc();

    // Phase 6.1 — scope theo store
    List<ComboLineTemplate> findAllByStoreIdAndIsActiveTrueOrderByNameAsc(Long storeId);
    List<ComboLineTemplate> findAllByStoreIdOrderByIsActiveDescNameAsc(Long storeId);

    /**
     * Phase 6.1 — tìm tất cả template có member trỏ vào ingredient này.
     * Dùng khi xóa NL: phải loại member khỏi mọi template có nó.
     */
    @Query("SELECT DISTINCT t FROM ComboLineTemplate t JOIN t.members m " +
            "WHERE m.ingredient.id = :ingredientId")
    List<ComboLineTemplate> findAllContainingIngredient(@Param("ingredientId") Long ingredientId);
}
