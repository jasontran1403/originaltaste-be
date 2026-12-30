// repository/pos/PosCustomerRepository.java
package com.originaltaste.server.repository.pos;

import com.originaltaste.server.entity.pos.PosCustomer;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PosCustomerRepository extends JpaRepository<PosCustomer, Long> {

    Optional<PosCustomer> findByPhone(String phone);

    List<PosCustomer> findByPhoneContaining(String phone);

    List<PosCustomer> findByStoreId(long storeId);

    @Query("SELECT c FROM PosCustomer c WHERE c.storeId = :storeId AND (" +
            "LOWER(c.phone) LIKE LOWER(CONCAT('%', :q, '%')) OR " +
            "LOWER(c.name)  LIKE LOWER(CONCAT('%', :q, '%')))")
    List<PosCustomer> searchByStoreId(
            @Param("storeId") Long storeId,
            @Param("q") String q);

    /**
     * Phase #10 — Tìm khách trong 1 cửa hàng theo MST (so khớp nguyên chuỗi,
     * kể cả phần "-xxx" của chi nhánh). Dùng để chặn trùng MST khi tạo/sửa khách.
     */
    List<PosCustomer> findByStoreIdAndTaxCode(long storeId, String taxCode);
}