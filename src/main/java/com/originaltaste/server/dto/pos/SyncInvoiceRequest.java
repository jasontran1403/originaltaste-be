package com.originaltaste.server.dto.pos;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * Request body cho POST /api/pos/orders/{id}/sync-invoice.
 *
 * Phase 6.2:
 *   - comboSplitMode cấp đơn áp cho MỌI món combo trong đơn.
 *   - ItemOverride.comboSplitMode cấp item (ưu tiên cao hơn).
 *
 * Phase #24:
 *   - removedItemIds: FE cho phép bỏ món khỏi giỏ trước khi đồng bộ.
 *     BE sẽ skip các itemId này khi copy sang store hóa đơn.
 */
@Data
public class SyncInvoiceRequest {

    /**
     * "MERGED" | "SPLIT" | null.
     * Áp cho MỌI PosOrderItem.isCombo = true trong đơn copy.
     * null → giữ nguyên comboSplitMode của đơn gốc.
     *
     * Phase #24 — FE mặc định "SPLIT" khi đơn có món combo.
     */
    private String comboSplitMode;

    private List<ItemOverride> items;

    /**
     * Phase #24 — IDs các PosOrderItem user đã bỏ khỏi giỏ.
     * BE sẽ KHÔNG copy các item này sang bản hóa đơn.
     * Rỗng/null → copy toàn bộ item như trước.
     */
    private List<Long> removedItemIds;

    /**
     * Phase #35 — User POS override thông tin xuất hóa đơn trên sheet sync.
     * Áp cho BẢN COPY, KHÔNG sửa đơn gốc.
     *
     * Semantic:
     *   - null / enabled=false  → giữ hành vi cũ (lấy từ source, fallback
     *                             populate từ customer nếu source trống).
     *   - enabled=true + taxCode có giá trị → bản copy xuất HĐ GTGT B2B theo
     *                             4 field override.
     *   - enabled=true + taxCode blank      → bản copy xuất HĐ khách lẻ
     *                             (clear hết invoice info trên copy).
     */
    private InvoiceOverride invoiceOverride;

    /**
     * Phase #14 — true → KHÔNG hiện dòng "Chiết khấu hóa đơn" trên HĐ; thay vào
     * đó chiết khấu tổng bill được PHÂN BỔ vào giá từng món (VAT tính trên giá
     * sau giảm), tổng vẫn = số khách trả. Dùng khi kế toán muốn HĐ không có
     * dòng chiết khấu riêng. null/false → giữ hành vi cũ (dòng CK riêng).
     */
    private Boolean bakeBillDiscount;

    /**
     * Phase #20 — Tổng hóa đơn CHÍNH THỨC do sheet gửi (đúng số kế toán thấy &
     * duyệt, đã gồm sửa giá món). BE dùng làm finalAmount của bản copy thay vì
     * ép về finalAmount gốc → nâng giá món thì tổng HĐ tăng đúng, không đẻ giảm
     * giá sai. null → fallback finalAmount gốc như cũ.
     */
    private BigDecimal invoiceTotal;

    @Data
    public static class ItemOverride {
        private Long itemId;
        private BigDecimal unitPrice;
        private Integer vatPercent;

        /**
         * "MERGED" | "SPLIT" | null — override riêng cho 1 item.
         * Ưu tiên cao hơn SyncInvoiceRequest.comboSplitMode cấp đơn.
         */
        private String comboSplitMode;
    }

    /**
     * Phase #35 — Payload override thông tin xuất HĐ từ POS.
     *
     * 4 field hiển thị trên HĐ Viettel:
     *   - buyerName       → "Tên người mua hàng" (field Customer's name)
     *   - taxCode         → "Mã số thuế"          (quyết định B2C hay B2B)
     *   - companyName     → "Tên đơn vị"
     *   - companyAddress  → "Địa chỉ"
     */
    @Data
    public static class InvoiceOverride {
        private Boolean enabled;
        private String  buyerName;
        private String  taxCode;
        private String  companyName;
        private String  companyAddress;
    }
}
