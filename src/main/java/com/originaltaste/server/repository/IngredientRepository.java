package com.originaltaste.server.repository;

import com.originaltaste.server.entity.Ingredient;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface IngredientRepository extends JpaRepository<Ingredient, Long> {

    List<Ingredient> findByIsActiveTrue();
    Optional<Ingredient> findByIdAndIsActiveTrue(Long id);
    List<Ingredient> findByIsActiveTrue(Pageable pageable);
    List<Ingredient> findByIsActiveTrueOrderByNameAsc();

    boolean existsBySkuIgnoreCaseAndIsActiveTrue(String sku);
    boolean existsBySkuIgnoreCaseAndIdNotAndIsActiveTrue(String sku, Long id);
}