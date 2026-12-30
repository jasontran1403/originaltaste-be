package com.originaltaste.server.dto.pos;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * DTO trả về cho 1 nguyên liệu đã chọn trong order item.
 * Bao gồm unitWeights để client hiển thị lại định lượng từng unit.
 */
@Data
@Builder
public class PosOrderItemIngredientResponse {

    private Long   ingredientId;
    private String ingredientName;
    private String ingredientImageUrl;
    /** Giá addon gốc lúc bán (giá niêm yết / khách trả). */
    private BigDecimal addonPrice;

    /** Giá addon thực nhận sau giảm giá app + phí sàn. Offline = addonPrice. */
    private BigDecimal addonPriceNet;

    /** Số lần chọn (số unit). */
    private Integer selectedCount;

    /**
     * Định lượng mặc định mỗi unit (snapshot từ PosVariantIngredient.stockDeductPerUnit).
     * VD: 0.2 (kg/miếng).
     */
    private BigDecimal defaultDeductPerUnit;

    /**
     * Danh sách định lượng từng unit (nếu user đã override).
     * null = không override, dùng defaultDeductPerUnit × selectedCount.
     * VD: [0.31, 0.29, 0.32]
     */
    private List<BigDecimal> unitWeights;

    /** Tổng lượng trừ kho = sum(unitWeights) hoặc selectedCount × defaultDeductPerUnit. */
    private BigDecimal quantityUsed;

    /**
     * Phase #17 — Combo group dùng trên HĐ (gộp nhiều NL thành 1 dòng),
     *            snapshot từ PosOrderItemIngredient.comboInvoiceGroup.
     */
    private String comboInvoiceGroup;

    /**
     * Phase #17 — SL override cho nhóm combo trên HĐ (nếu có).
     *            FE multiply selectedCount × comboInvoiceGroupQty để hiện tổng NL.
     */
    private Integer comboInvoiceGroupQty;

    /**
     * Phase #38 — Đơn vị tính CHÍNH của NL (snapshot từ PosIngredient.unit).
     * Dùng cho kho / báo cáo. VD: "Túi", "Cây", "Kg"...
     * Riêng HĐ GTGT khi món bán theo định lượng, prefer ingredientLooseUnit.
     */
    private String ingredientUnit;

    /**
     * Phase #40 — Đơn vị BÁN LẺ của NL (snapshot từ PosIngredient.looseUnit).
     * VD: "Kg" cho "Lõi vai bò" (unit="Túi"). null nếu NL không bật
     * looseSaleEnabled lúc tạo order. FE + HĐ dùng để render đúng đơn vị
     * trên dòng HĐ cho món bán theo định lượng.
     */
    private String ingredientLooseUnit;
}