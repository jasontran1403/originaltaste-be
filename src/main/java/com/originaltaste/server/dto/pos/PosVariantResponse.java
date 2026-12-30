package com.originaltaste.server.dto.pos;

import com.originaltaste.server.entity.pos.TemplateType;
import lombok.*;
import java.util.List;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class PosVariantResponse {
    private Long id;
    private String groupName;
    private Integer minSelect;
    private Integer maxSelect;
    private Boolean allowRepeat;
    private Integer displayOrder;
    private Boolean isActive;
    private Boolean isAddonGroup;
    private Boolean isDefault;
    private List<PosVariantIngredientResponse> ingredients;

    /**
     * Phase 6.1 — Danh sách slot template (combo).
     * FE dùng list này để render UI picker slot-based; `ingredients` là derived
     * (tương thích logic kho/HĐ cũ).
     */
    private List<TemplateSlotOut> templateSlots;

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class TemplateSlotOut {
        private Long id;
        private Long templateId;
        private String templateName;
        private TemplateType templateType;
        private Integer overrideQty;
        private Integer maxSelect;
        private Integer displayOrder;
        private Integer memberCount;   // số member của template (tiện cho UI)
    }
}
