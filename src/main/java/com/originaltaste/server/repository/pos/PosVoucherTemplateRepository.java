package com.originaltaste.server.repository.pos;

import com.originaltaste.server.entity.pos.PosVoucherTemplate;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface PosVoucherTemplateRepository
        extends JpaRepository<PosVoucherTemplate, Long> {
    List<PosVoucherTemplate> findByStoreIdAndActiveTrue(Long storeId);
}
