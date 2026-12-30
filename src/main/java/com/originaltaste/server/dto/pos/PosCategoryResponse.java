package com.originaltaste.server.dto.pos;

import lombok.*;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class PosCategoryResponse {
    private Long id;
    private String name;
    private String imageUrl;
    private Integer displayOrder;
    private Boolean isActive;
    private Boolean singlePrice; // true = category Lạnh, chỉ 1 giá
    private Boolean isCombo;      // true = danh mục Combo
    private Integer productCount;
}
