// entity/pos/PosOrder.java
package com.originaltaste.server.entity.pos;

import com.originaltaste.server.entity.User;
import com.originaltaste.server.enumtype.OrderSource;
import com.originaltaste.server.enumtype.PosOrderStatus;
import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "pos_order")
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class PosOrder {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_code", unique = true, nullable = false)
    private String orderCode;

    @Column(name = "app_order_code", length = 50)
    private String appOrderCode;

    /**
     * Phase 6.2 (Fix #8) — Idempotency key do app sinh (UUID) khi user bấm
     * "Tạo đơn". Giúp chống tạo đơn trùng khi:
     *   - User double-tap nút tạo đơn nhanh hơn setState re-render
     *   - Network glitch: FE retry khi BE đã nhận & tạo xong nhưng response không tới
     *
     * BE check trước khi insert: nếu đã có row với clientRequestId này → return
     * đơn cũ thay vì tạo mới. UNIQUE INDEX cũng chặn ở DB-level cho chắc.
     * null = đơn cũ (trước Phase 6.2) hoặc đơn từ hệ thống nội bộ (webhook sàn).
     */
    @Column(name = "client_request_id", length = 36, unique = true)
    private String clientRequestId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "shift_id", nullable = false)
    @ToString.Exclude @EqualsAndHashCode.Exclude
    private PosShift shift;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by", nullable = false)
    @ToString.Exclude @EqualsAndHashCode.Exclude
    private User createdBy;

    @Enumerated(EnumType.STRING)
    @Column(name = "order_source", nullable = false)
    private OrderSource orderSource;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PosOrderStatus status;

    @Column(name = "evoucher_id")
    private Long eVoucherId;

    @Column(name = "evoucher_code", length = 32)
    private String eVoucherCode;

    @Column(name = "evoucher_discount_amount", precision = 14, scale = 2)
    private BigDecimal eVoucherDiscountAmount;

    @Column(name = "total_amount", nullable = false, precision = 10, scale = 2)
    private BigDecimal totalAmount;

    @Column(name = "total_vat_amount", nullable = false, precision = 10, scale = 2)
    private BigDecimal totalVatAmount;

    @Column(precision = 12, scale = 2) @Builder.Default
    private BigDecimal discountAmount = BigDecimal.ZERO;

    @Column(length = 200)
    private String discountNote;

    @Column(name = "final_amount", nullable = false, precision = 10, scale = 2)
    private BigDecimal finalAmount;

    @Column(name = "platform_rate", precision = 6, scale = 4) @Builder.Default
    private BigDecimal platformRate = BigDecimal.ZERO;

    @Column(name = "platform_fee_amount", precision = 12, scale = 2) @Builder.Default
    private BigDecimal platformFeeAmount = BigDecimal.ZERO;

    @Column(name = "customer_phone", length = 20)
    private String customerPhone;

    @Column(name = "customer_name", length = 100)
    private String customerName;

    @Column(columnDefinition = "TEXT")
    private String note;

    @Column(name = "payment_method", length = 30) @Builder.Default
    private String paymentMethod = "CASH";

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    @Column(name = "updated_at", nullable = false)
    private Long updatedAt;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    @ToString.Exclude @EqualsAndHashCode.Exclude @Builder.Default
    private List<PosOrderItem> items = new ArrayList<>();

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "store_id")
    @ToString.Exclude @EqualsAndHashCode.Exclude
    private PosStore store;

    // ═══════════════════════════════════════════════════════════════
    // ❖ ĐƠN COPY (cầu nối sang tài khoản ot-447hvb để xuất hóa đơn)
    //   - isCopied = true  : đơn này là BẢN COPY, KHÔNG được tính vào
    //                        báo cáo doanh thu / thống kê / kết ca.
    //   - isCopied = false : đơn gốc, tính bình thường (default).
    //   - copySourceOrderId: id của đơn gốc (chỉ set khi isCopied=true).
    // ═══════════════════════════════════════════════════════════════
    @Column(name = "is_copied", nullable = false)
    @Builder.Default
    private Boolean isCopied = false;

    @Column(name = "copy_source_order_id")
    private Long copySourceOrderId;

    @Column(name = "invoice_token", unique = true, length = 36)
    private String invoiceToken;

    @Column(name = "invoice_tax_code", length = 50)
    private String invoiceTaxCode;

    @Column(name = "invoice_company_name", length = 200)
    private String invoiceCompanyName;

    @Column(name = "invoice_email", length = 200)
    private String invoiceEmail;

    /**
     * Phase #14 — Bản copy: true → HĐ KHÔNG hiện dòng "Chiết khấu hóa đơn", thay
     * vào đó chiết khấu tổng bill được phân bổ vào giá từng món (VAT trên giá sau
     * giảm). null/false → giữ dòng CK riêng như cũ.
     */
    @Column(name = "bake_bill_discount")
    private Boolean bakeBillDiscount = false;

    @Column(name = "invoice_submitted_at")
    private Long invoiceSubmittedAt;

    @Column(name = "einvoice_no", length = 50)
    private String eInvoiceNo;

    @Column(name = "einvoice_issued_date")
    private Long eInvoiceIssuedDate;

    @Column(name = "einvoice_pdf_url", length = 500)
    private String eInvoicePdfUrl;

    @Column(name = "einvoice_status", length = 20)
    private String eInvoiceStatus;

    @Column(name = "einvoice_transaction_id", length = 100)
    private String eInvoiceTransactionId;

    @Column(name = "einvoice_template_code", length = 20)
    private String eInvoiceTemplateCode;

    @Column(name = "einvoice_series", length = 20)
    private String eInvoiceSeries;

    /**
     * 2026-12-29 — Trạng thái chấp nhận từ CQT (Cơ quan Thuế). Giá trị:
     *   PENDING      = đã gửi CQT, đang chờ phản hồi
     *   ACCEPTED     = CQT đã chấp nhận (cấp mã / xác nhận)
     *   REJECTED     = CQT từ chối
     *   null         = chưa gửi CQT hoặc chưa biết
     */
    @Column(name = "cqt_status", length = 20)
    private String cqtStatus;

    /** Mã CQT trả về khi chấp nhận (nếu có — chỉ các HĐ có mã của CQT). */
    @Column(name = "cqt_code", length = 50)
    private String cqtCode;

    /** Thời điểm (ms) CQT phản hồi cuối cùng. */
    @Column(name = "cqt_checked_at")
    private Long cqtCheckedAt;

    @Column(name = "invoice_address", length = 300)
    private String invoiceAddress;

    @Column(name = "gift_einvoice_no", length = 50)
    private String giftEInvoiceNo;

    @Column(name = "gift_einvoice_series", length = 20)
    private String giftEInvoiceSeries;

    @Column(name = "gift_einvoice_template_code", length = 20)
    private String giftEInvoiceTemplateCode;

    @Column(name = "gift_einvoice_status", length = 20)
    private String giftEInvoiceStatus;

    @Column(name = "gift_einvoice_issued_date")
    private Long giftEInvoiceIssuedDate;

    @Column(name = "gift_einvoice_transaction_id", length = 100)
    private String giftEInvoiceTransactionId;
}
