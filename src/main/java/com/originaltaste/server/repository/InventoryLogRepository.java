package com.originaltaste.server.repository;

import com.originaltaste.server.entity.InventoryLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface InventoryLogRepository extends JpaRepository<InventoryLog, Long> {
    Page<InventoryLog> findByIngredientIdOrderByCreatedAtDesc(Long ingredientId, Pageable pageable);
}
