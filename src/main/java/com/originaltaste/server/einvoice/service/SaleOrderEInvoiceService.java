package com.originaltaste.server.einvoice.service;

import com.originaltaste.server.einvoice.ViettelEInvoiceConfig;
import com.originaltaste.server.einvoice.dto.EInvoiceRequestDto.BusinessBuyerInfo;
import com.originaltaste.server.einvoice.dto.EInvoiceRequestDto.EInvoiceResult;
import com.originaltaste.server.einvoice.dto.ViettelInvoiceDto.*;
import com.originaltaste.server.entity.Order;
import com.originaltaste.server.entity.OrderItem;
import com.originaltaste.server.repository.OrderRepository;
import com.originaltaste.server.repository.ProductRepository;
import com.originaltaste.server.utils.NumberToWordsVN;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dựng hóa đơn điện tử Viettel cho ĐƠN SỈ/LẺ (entity {@link Order}).
 *
 * Khác biệt quan trọng so với đơn POS:
 *   • POS  : giá món đã BAO GỒM VAT  → phải tách ngược ra.
 *   • Sỉ/lẻ: OrderItem.unitPrice CHƯA gồm VAT, chiết khấu áp ở cấp đơn (%),
 *            VAT tính trên số tiền SAU chiết khấu (xem OrderServiceImpl).
 *
 * Vì vậy ở đây chiết khấu được phân bổ về từng dòng (itemDiscount) thay vì
 * tạo thêm một dòng "chiết khấu tổng" như bên POS — cách này khớp với cách
 * VAT đã được tính và lưu trong DB.
 *
 * Toàn bộ phần ký số / gọi API Viettel được tái sử dụng từ
 * {@link ViettelEInvoiceService#issuePreparedInvoice} và
 * {@link ViettelEInvoiceService#previewPreparedInvoice}.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class SaleOrderEInvoiceService {

    private final ViettelEInvoiceService einvoiceService;
    private final ViettelEInvoiceConfig config;
    private final OrderRepository orderRepository;
    private final ProductRepository productRepository;

    private static final String WALK_IN_BUYER_CODE = "KL_NTD";
    private static final String RETAIL_BUYER_NAME = "Bán cho người tiêu dùng";

    /** Chênh lệch làm tròn tối đa (VND) còn được phép tự động bù vào tiền thuế. */
    private static final long MAX_ROUNDING_FIX = 1000L;

    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter VN_DT = DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy");

    // ════════════════════════════════════════════════════════════════
    // PUBLIC
    // ════════════════════════════════════════════════════════════════

    /** Phát hành hóa đơn cho đơn sỉ/lẻ. buyerOverride = null → lấy thông tin từ đơn. */
    public EInvoiceResult issueInvoice(Order order, BusinessBuyerInfo buyerOverride) {
        return issueInvoice(order, buyerOverride, false);
    }

    /** draft = true → lưu hóa đơn NHÁP để kiểm tra; false → phát hành chính thức. */
    public EInvoiceResult issueInvoice(Order order, BusinessBuyerInfo buyerOverride, boolean draft) {
        CreateInvoiceRequest req = buildInvoiceRequest(order, resolveBuyer(order, buyerOverride));
        return draft
                ? einvoiceService.issuePreparedDraft(req)
                : einvoiceService.issuePreparedInvoice(req);
    }

    /** Xem trước PDF (base64), không phát hành, không lưu DB. */
    public String previewInvoice(Order order, BusinessBuyerInfo buyerOverride) {
        return einvoiceService.previewPreparedInvoice(
                buildInvoiceRequest(order, resolveBuyer(order, buyerOverride)));
    }

    // ════════════════════════════════════════════════════════════════
    // Người mua
    // ════════════════════════════════════════════════════════════════

    /**
     * Ưu tiên thông tin FE gửi lên, thiếu field nào thì lấy từ đơn hàng.
     * Có MST  → hóa đơn doanh nghiệp (buyerNotGetInvoice = "0", có buyerTaxCode).
     * Không   → hóa đơn cá nhân, vẫn ghi tên KH (buyerNotGetInvoice = "0").
     */
    public BuyerInfo resolveBuyer(Order order, BusinessBuyerInfo o) {
        String taxCode = firstNonBlank(o != null ? o.getTaxCode() : null, order.getTaxCode());
        String company = firstNonBlank(o != null ? o.getCompanyName() : null,
                order.getCompanyName(), order.getShortName());
        String address = firstNonBlank(o != null ? o.getAddress() : null,
                order.getCompanyAddress(), order.getDeliveryAddress(), order.getShippingAddress());
        String email = firstNonBlank(o != null ? o.getEmail() : null,
                order.getInvoiceEmail(), order.getCustomerEmail());
        String phone = firstNonBlank(o != null ? o.getPhone() : null,
                order.getCompanyPhone(), order.getCustomerPhone());
        String person = firstNonBlank(order.getContactName(), order.getCustomerName());
        String buyerCode = resolveBuyerCode(order);

        if (isBlank(taxCode)) {
            // Khách lẻ / cá nhân — không có MST.
            //
            // 2026-12-10: KHÔNG gửi buyerAddressLine cho khách lẻ. Địa chỉ ở
            // DB (companyAddress / deliveryAddress / shippingAddress) là địa chỉ
            // giao hàng hoặc địa chỉ công ty khách — không phải địa chỉ của
            // "người tiêu dùng cuối", nên lên hóa đơn sẽ gây hiểu nhầm. Hóa
            // đơn khách lẻ chỉ cần ghi tên "Bán cho người tiêu dùng" là đủ
            // theo Nghị định 123/2020.
            return BuyerInfo.builder()
                    .buyerName(RETAIL_BUYER_NAME)
                    .buyerCode(WALK_IN_BUYER_CODE)
                    .buyerEmail(email)
                    .buyerPhoneNumber(phone)
                    .buyerNotGetInvoice("0")
                    .build();
        }

        return BuyerInfo.builder()
                .buyerName(person)
                .buyerCode(buyerCode)
                .buyerLegalName(firstNonBlank(company, person))
                .buyerTaxCode(taxCode.trim())
                .buyerAddressLine(address)
                .buyerEmail(email)
                .buyerPhoneNumber(phone)
                .buyerNotGetInvoice("0")
                .build();
    }

    private String resolveBuyerCode(Order order) {
        String code = order.getCustomer() != null ? order.getCustomer().getCustomerCode() : null;
        return (code != null && !code.isBlank()) ? code.trim() : WALK_IN_BUYER_CODE;
    }

    private String skuOf(Long productId) {
        if (productId == null) return "";
        return productRepository.findById(productId)
                .map(p -> p.getSku() != null ? p.getSku() : "")
                .orElse("");
    }

    // ════════════════════════════════════════════════════════════════
    // Build request
    // ════════════════════════════════════════════════════════════════

    public CreateInvoiceRequest buildInvoiceRequest(Order order, BuyerInfo buyer) {
        List<Line> lines = buildLines(order);

        String invoiceSeries = config.invoiceSeriesFor(false);

        /* ═══════════════════════════════════════════════════════════════
         * 2026-12-10 — FIX LỖI "HÓA ĐƠN NHÁP BỊ GHI ĐÈ".
         *
         * Endpoint /InvoiceAPI/InvoiceWS/createOrUpdateInvoiceDraft/ của Viettel là
         * UPSERT theo transactionUuid:
         *   - Gửi UUID mới → tạo nháp mới.
         *   - Gửi UUID đã tồn tại → UPDATE nháp cũ.
         *   - Gửi null → Viettel upsert vào cùng một slot mặc định cho
         *     supplierTaxCode → nháp đẩy lên sau ghi đè nháp trước đó.
         *
         * Triệu chứng người dùng gặp: bấm phát hành đơn 0005 trước, rồi đến
         * đơn 0006. Hàng đợi backend xử lý tuần tự đúng thứ tự (0005 → 0006),
         * nhưng trên Viettel chỉ thấy nháp của 0006 — nháp của 0005 bị 0006
         * ghi đè. Trước fix này, ở log của 0005 txUuid=null (do set cứng
         * .transactionUuid(null)); từ nay mỗi đơn có UUID riêng → hai nháp
         * tồn tại độc lập trên Viettel.
         *
         * Nếu đơn đã có eInvoiceTransactionId (lần phát hành trước lỗi, giờ
         * phát hành lại) thì DÙNG LẠI UUID cũ → Viettel sẽ UPDATE đúng nháp đó,
         * không sinh thêm nháp rác.
         *
         * Không save() ngay ở đây vì buildInvoiceRequest còn được previewInvoice()
         * dùng — preview không được phép ghi vào DB. UUID sẽ được nhận lại qua
         * EInvoiceResult.transactionID (ViettelEInvoiceService copy đúng giá trị
         * ta gửi lên) và SaleInvoiceIssueService.doProcessIssue persist nó.
         * ═══════════════════════════════════════════════════════════════ */
        String txUuid = order.getEInvoiceTransactionId();
        if (txUuid == null || txUuid.isBlank()) {
            txUuid = java.util.UUID.randomUUID().toString();
        }

        GeneralInvoiceInfo generalInfo = GeneralInvoiceInfo.builder()
                // Đơn sỉ/lẻ → dải hóa đơn hiện tại (không dùng dải máy tính tiền)
                .invoiceType(config.invoiceTypeFor(false))
                .templateCode(config.templateCodeFor(false))
                .invoiceSeries(invoiceSeries)
                .currencyCode("VND")
                .exchangeRate(1)
                .adjustmentType("1")
                .paymentStatus(true)
                .cusGetInvoiceRight(true)
                .invoiceIssuedDate(resolveIssuedDate(order, invoiceSeries))
                .transactionUuid(txUuid)
                .build();

        List<PaymentMethod> payments = List.of(
                PaymentMethod.builder()
                        .paymentMethod(mapPaymentMethodCode(order.getPaymentMethod()))
                        .paymentMethodName(mapPaymentMethodName(order.getPaymentMethod()))
                        .build());

        return CreateInvoiceRequest.builder()
                .generalInvoiceInfo(generalInfo)
                .buyerInfo(buyer)
                .payments(payments)
                .itemInfo(toItemInfo(lines))
                .taxBreakdowns(toTaxBreakdowns(lines))
                .summarizeInfo(toSummarizeInfo(order, lines))
                .metadata(List.of(Metadata.builder()
                        .keyTag("invoiceNote")
                        .stringValue(order.getNotes() != null ? order.getNotes() : "")
                        .valueType("text")
                        .keyLabel("Ghi chú")
                        .build()))
                .build();
    }

    // ════════════════════════════════════════════════════════════════
    // Thời điểm lập hóa đơn — giữ thứ tự thời gian của dải (như POS)
    // ════════════════════════════════════════════════════════════════

    private Long resolveIssuedDate(Order order, String invoiceSeries) {
        Long ts = order.getCreatedAt();
        if (ts == null || ts <= 0) return null;

        long now = System.currentTimeMillis();
        if (ts > now) {
            log.warn("[EInvoice][Sale] Đơn {} có thời điểm tạo ở tương lai — để Viettel tự lấy giờ hiện tại.",
                    order.getOrderCode());
            return null;
        }

        Long lastIssued = orderRepository.findMaxEInvoiceIssuedDateBySeries(
                invoiceSeries, order.getId() != null ? order.getId() : -1L);

        if (lastIssued != null && ts < lastIssued) {
            throw new com.originaltaste.server.einvoice.EInvoiceException(
                    com.originaltaste.server.einvoice.EInvoiceException.Kind.UNKNOWN,
                    "Đơn " + order.getOrderCode() + " tạo lúc " + formatVn(ts)
                            + " nhưng dải " + invoiceSeries + " đã có hóa đơn lập lúc "
                            + formatVn(lastIssued) + ". Trong cùng một ký hiệu, hóa đơn số sau phải có "
                            + "thời điểm lập không sớm hơn số trước, nên hãy phát hành các đơn theo đúng "
                            + "thứ tự thời gian tạo đơn.",
                    null);
        }
        return ts;
    }

    private static String formatVn(long epochMs) {
        return Instant.ofEpochMilli(epochMs).atZone(VN_ZONE).format(VN_DT);
    }

    // ════════════════════════════════════════════════════════════════
    // Tính tiền từng dòng
    // ════════════════════════════════════════════════════════════════

    /** Một dòng hàng đã quy về số nguyên VND, đã phân bổ chiết khấu và thuế. */
    private static final class Line {
        OrderItem  src;
        int        pct;                  // thuế suất thực (0/5/8/10)
        BigDecimal qty;
        BigDecimal unitPrice;            // chưa VAT
        BigDecimal amountNoTax;          // qty * unitPrice, trước CK
        BigDecimal itemDiscount;         // tiền CK phân bổ cho dòng
        BigDecimal amountAfterDiscount;  // amountNoTax - itemDiscount
        BigDecimal taxAmount;
    }

    /**
     * 1. Làm tròn từng dòng về VND nguyên.
     * 2. Phân bổ chiết khấu tổng theo tỷ trọng, phần dư dồn vào dòng cuối
     *    → Σ itemDiscount == chiết khấu của đơn.
     * 3. Gom nhóm theo thuế suất, tính thuế trên tiền SAU chiết khấu của nhóm,
     *    rồi rải ngược về từng dòng → Σ taxAmount của nhóm khớp tuyệt đối.
     * 4. Bù chênh lệch làm tròn (nếu có) để tổng tiền thanh toán trên hóa đơn
     *    đúng bằng finalAmount khách đã trả.
     */
    private List<Line> buildLines(Order order) {
        List<OrderItem> items = order.getOrderItems();
        if (items == null || items.isEmpty())
            throw new IllegalStateException("Đơn hàng không có dòng hàng nào để xuất hóa đơn");

        List<Line> lines = new ArrayList<>();
        BigDecimal sumNoTax = BigDecimal.ZERO;

        for (OrderItem it : items) {
            Line l = new Line();
            l.src         = it;
            l.pct         = it.getVatRate() != null ? it.getVatRate() : 0;
            l.qty         = nz(it.getQuantity());
            l.amountNoTax = vnd(nz(it.getSubtotal()));
            // unitPrice suy ngược từ amount đã làm tròn để quantity × unitPrice khớp
            l.unitPrice   = l.qty.compareTo(BigDecimal.ZERO) > 0
                    ? l.amountNoTax.divide(l.qty, 2, RoundingMode.HALF_UP)
                    : vnd(nz(it.getUnitPrice()));
            l.itemDiscount        = BigDecimal.ZERO;
            l.amountAfterDiscount = l.amountNoTax;
            l.taxAmount           = BigDecimal.ZERO;
            lines.add(l);
            sumNoTax = sumNoTax.add(l.amountNoTax);
        }

        // ── B2: phân bổ chiết khấu ──────────────────────────────────
        BigDecimal totalDiscount = vnd(nz(order.getDiscountAmount()));
        if (totalDiscount.compareTo(BigDecimal.ZERO) > 0
                && sumNoTax.compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal allocated = BigDecimal.ZERO;
            for (int i = 0; i < lines.size(); i++) {
                Line l = lines.get(i);
                BigDecimal d = (i == lines.size() - 1)
                        ? totalDiscount.subtract(allocated)                 // dòng cuối ôm phần dư
                        : vnd(totalDiscount.multiply(l.amountNoTax)
                        .divide(sumNoTax, 10, RoundingMode.HALF_UP));
                l.itemDiscount        = d;
                l.amountAfterDiscount = l.amountNoTax.subtract(d);
                allocated = allocated.add(d);
            }
        }

        // ── B3: thuế theo nhóm thuế suất ────────────────────────────
        Map<Integer, List<Line>> byRate = new LinkedHashMap<>();
        for (Line l : lines) byRate.computeIfAbsent(l.pct, k -> new ArrayList<>()).add(l);

        for (Map.Entry<Integer, List<Line>> e : byRate.entrySet()) {
            int pct = e.getKey();
            List<Line> group = e.getValue();
            if (pct <= 0) continue;                                 // không chịu thuế

            BigDecimal taxable = BigDecimal.ZERO;
            for (Line l : group) taxable = taxable.add(l.amountAfterDiscount);

            BigDecimal groupTax = vnd(taxable.multiply(BigDecimal.valueOf(pct))
                    .divide(BigDecimal.valueOf(100), 10, RoundingMode.HALF_UP));

            BigDecimal allocated = BigDecimal.ZERO;
            for (int i = 0; i < group.size(); i++) {
                Line l = group.get(i);
                BigDecimal t = (i == group.size() - 1)
                        ? groupTax.subtract(allocated)
                        : (taxable.compareTo(BigDecimal.ZERO) == 0
                        ? BigDecimal.ZERO
                        : vnd(groupTax.multiply(l.amountAfterDiscount)
                        .divide(taxable, 10, RoundingMode.HALF_UP)));
                l.taxAmount = t;
                allocated = allocated.add(t);
            }
        }

        reconcileWithFinalAmount(order, lines);
        return lines;
    }

    /**
     * Bù chênh lệch làm tròn để tổng tiền thanh toán trên hóa đơn == finalAmount.
     * Chênh lệch chỉ nên là vài đồng; nếu lớn hơn ngưỡng thì ghi log cảnh báo
     * và giữ nguyên số tính được (không tự ý sửa số tiền lớn).
     */
    private void reconcileWithFinalAmount(Order order, List<Line> lines) {
        BigDecimal computed = BigDecimal.ZERO;
        for (Line l : lines) computed = computed.add(l.amountAfterDiscount).add(l.taxAmount);

        BigDecimal expected = vnd(nz(order.getFinalAmount()));
        BigDecimal delta    = expected.subtract(computed);
        if (delta.compareTo(BigDecimal.ZERO) == 0) return;

        if (delta.abs().longValue() > MAX_ROUNDING_FIX) {
            log.warn("[EInvoice][Sale] {} — lệch {} VND giữa finalAmount({}) và tổng tính lại({}), giữ nguyên số tính lại",
                    order.getOrderCode(), delta, expected, computed);
            return;
        }

        // Dồn chênh lệch vào dòng chịu thuế cuối cùng
        for (int i = lines.size() - 1; i >= 0; i--) {
            Line l = lines.get(i);
            if (l.pct > 0) {
                l.taxAmount = l.taxAmount.add(delta);
                log.info("[EInvoice][Sale] {} — bù {} VND làm tròn vào thuế dòng #{}",
                        order.getOrderCode(), delta, i + 1);
                return;
            }
        }
        // Không có dòng chịu thuế → bù vào tiền hàng dòng cuối
        Line last = lines.get(lines.size() - 1);
        last.amountAfterDiscount = last.amountAfterDiscount.add(delta);
        log.info("[EInvoice][Sale] {} — bù {} VND làm tròn vào tiền hàng dòng cuối",
                order.getOrderCode(), delta);
    }

    // ════════════════════════════════════════════════════════════════
    // Map sang DTO Viettel
    // ════════════════════════════════════════════════════════════════

    private List<ItemInfo> toItemInfo(List<Line> lines) {
        List<ItemInfo> result = new ArrayList<>();
        int no = 1;
        for (Line l : lines) {
            OrderItem it = l.src;
            String name = it.getProductName();
            if (!isBlank(it.getVariantName())) name = name + " - " + it.getVariantName();

            result.add(ItemInfo.builder()
                    .lineNumber(no++)
                    .selection(1)
                    .itemCode(skuOf(it.getProductId()))
                    .itemName(name)
                    .unitName(capitalize(firstNonBlank(it.getUnit(), "Cái")))
                    .quantity(l.qty)
                    .unitPrice(l.unitPrice)
                    .itemTotalAmountWithoutTax(l.amountNoTax)
                    .itemTotalAmountAfterDiscount(l.amountAfterDiscount)
                    .itemTotalAmountWithTax(l.amountAfterDiscount.add(l.taxAmount))
                    .itemDiscount(l.itemDiscount.compareTo(BigDecimal.ZERO) > 0 ? l.itemDiscount : null)
                    .taxPercentage(viettelTaxCode(l.pct))
                    .taxAmount(l.taxAmount)
                    .isIncreaseItem(null)
                    .build());
        }
        return result;
    }

    private List<TaxBreakdown> toTaxBreakdowns(List<Line> lines) {
        Map<Integer, BigDecimal[]> groups = new LinkedHashMap<>();
        for (Line l : lines) {
            groups.merge(viettelTaxCode(l.pct),
                    new BigDecimal[]{l.amountAfterDiscount, l.taxAmount},
                    (a, b) -> new BigDecimal[]{a[0].add(b[0]), a[1].add(b[1])});
        }
        List<TaxBreakdown> out = new ArrayList<>();
        groups.forEach((pct, v) -> out.add(TaxBreakdown.builder()
                .taxPercentage(pct).taxableAmount(v[0]).taxAmount(v[1]).build()));
        return out;
    }

    private SummarizeInfo toSummarizeInfo(Order order, List<Line> lines) {
        BigDecimal sumNoTax   = BigDecimal.ZERO;
        BigDecimal afterDisc  = BigDecimal.ZERO;
        BigDecimal totalTax   = BigDecimal.ZERO;
        BigDecimal totalDisc  = BigDecimal.ZERO;

        for (Line l : lines) {
            sumNoTax  = sumNoTax.add(l.amountNoTax);
            afterDisc = afterDisc.add(l.amountAfterDiscount);
            totalTax  = totalTax.add(l.taxAmount);
            totalDisc = totalDisc.add(l.itemDiscount);
        }
        BigDecimal totalWithTax = afterDisc.add(totalTax);

        return SummarizeInfo.builder()
                .sumOfTotalLineAmountWithoutTax(sumNoTax)
                .totalAmountAfterDiscount(afterDisc)
                .totalAmountWithoutTax(afterDisc)
                .totalTaxAmount(totalTax)
                .totalAmountWithTax(totalWithTax)
                .totalAmountWithTaxInWords(NumberToWordsVN.convert(totalWithTax.longValue()))
                .discountAmount(totalDisc.compareTo(BigDecimal.ZERO) > 0 ? totalDisc : null)
                .build();
    }

    // ════════════════════════════════════════════════════════════════
    // Helpers
    // ════════════════════════════════════════════════════════════════

    /** Viettel: -2 = không chịu thuế. Thuế suất 0 của đơn sỉ/lẻ hiểu là không chịu thuế. */
    private int viettelTaxCode(int pct) {
        return pct <= 0 ? -2 : pct;
    }

    private static BigDecimal vnd(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(0, RoundingMode.HALF_UP);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String firstNonBlank(String... vals) {
        for (String v : vals) if (!isBlank(v)) return v.trim();
        return null;
    }

    /** Viết hoa chữ cái đầu, giữ nguyên phần còn lại. "cái" → "Cái", "hộp" → "Hộp". */
    private static String capitalize(String s) {
        if (s == null || s.isEmpty()) return s;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private String mapPaymentMethodName(String m) {
        if (m == null) return "TM";
        return switch (m.toUpperCase()) {
            case "CASH", "TIENMAT" -> "TM";
            case "BANK_TRANSFER", "TRANSFER", "CARD", "MOMO", "VNPAY", "ZALOPAY" -> "CK";
            default -> "TM/CK";
        };
    }

    private String mapPaymentMethodCode(String m) {
        if (m == null) return "1";
        return switch (m.toUpperCase()) {
            case "CASH", "TIENMAT" -> "1";
            case "BANK_TRANSFER", "TRANSFER", "MOMO", "VNPAY", "ZALOPAY", "CARD" -> "2";
            default -> "1";
        };
    }
}