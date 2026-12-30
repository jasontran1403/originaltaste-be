package com.originaltaste.server.repository;

import com.originaltaste.server.entity.Product;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ProductRepository extends JpaRepository<Product, Long> {

    List<Product> findByIsActiveTrue();

    Optional<Product> findByIdAndIsActiveTrue(Long id);

    boolean existsBySkuIgnoreCaseAndIsActiveTrue(String sku);
    boolean existsBySkuIgnoreCaseAndIdNotAndIsActiveTrue(String sku, Long id);
}