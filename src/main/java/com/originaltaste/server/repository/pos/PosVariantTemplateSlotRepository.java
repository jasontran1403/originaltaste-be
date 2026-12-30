package com.originaltaste.server.repository.pos;

import com.originaltaste.server.entity.pos.PosVariant;
import com.originaltaste.server.entity.pos.PosVariantTemplateSlot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;

import java.util.List;

public interface PosVariantTemplateSlotRepository extends JpaRepository<PosVariantTemplateSlot, Long> {
    List<PosVariantTemplateSlot> findByVariant(PosVariant variant);

    @Modifying
    void deleteByVariant(PosVariant variant);

    boolean existsByTemplate_Id(Long templateId);
}
