package com.originaltaste.server.einvoice.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.originaltaste.server.einvoice.ViettelEInvoiceConfig;
import com.originaltaste.server.einvoice.dto.EInvoiceRequestDto.BusinessBuyerInfo;
import com.originaltaste.server.einvoice.dto.EInvoiceRequestDto.EInvoiceResult;
import com.originaltaste.server.einvoice.dto.ViettelInvoiceDto;
import com.originaltaste.server.einvoice.dto.ViettelInvoiceDto.*;
import com.originaltaste.server.einvoice.entity.EInvoiceStore;
import com.originaltaste.server.entity.pos.PosOrder;
import com.originaltaste.server.entity.pos.PosOrderItem;
import com.originaltaste.server.entity.pos.PosOrderItemIngredient;
import com.originaltaste.server.enumtype.OrderSource;
import com.originaltaste.server.repository.pos.PosOrderRepository;
import com.originaltaste.server.repository.pos.PosVariantRepository;
import com.originaltaste.server.repository.pos.PosVariantIngredientRepository;
import com.originaltaste.server.utils.NumberToWordsVN;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

@Service
@Log4j2
public class ViettelEInvoiceService {

    private final ViettelEInvoiceConfig config;
    private final RestTemplate          restTemplate;
    private final ObjectMapper          objectMapper;

    private final AtomicReference<String> cachedToken    = new AtomicReference<>();
    private final AtomicLong              tokenExpiresAt = new AtomicLong(0);

    private final UsbTokenSigner usbTokenSigner;

    private final PosVariantRepository           posVariantRepository;
    private final PosVariantIngredientRepository posVariantIngredientRepository;
    private final PosOrderRepository             posOrderRepository;
    private final com.originaltaste.server.repository.pos.PosProductRepository posProductRepository;

    private static final String POS_RETAIL_BUYER_CODE   = "KL_NTD";
    private static final String POS_BUSINESS_BUYER_CODE  = "NO_CODE";

    private static final java.util.Set<String> POS_STORES_TECHCOMBANK =
            java.util.Set.of("MOA", "OT0001");
    private static final String TECHCOMBANK_ACCOUNT = "597356886";
    private static final String TECHCOMBANK_NAME    =
            "Ngân hàng TMCP Kỹ thương Việt Nam (Techcombank)";

    public ViettelEInvoiceService(ViettelEInvoiceConfig config,
                                  RestTemplate restTemplate,
                                  ObjectMapper objectMapper,
                                  UsbTokenSigner usbTokenSigner,
                                  PosVariantRepository posVariantRepository,
                                  PosVariantIngredientRepository posVariantIngredientRepository,
                                  PosOrderRepository posOrderRepository,
                                  com.originaltaste.server.repository.pos.PosProductRepository posProductRepository) {
        this.config         = config;
        this.restTemplate   = restTemplate;
        this.objectMapper   = objectMapper;
        this.usbTokenSigner = usbTokenSigner;
        this.posVariantRepository           = posVariantRepository;
        this.posVariantIngredientRepository = posVariantIngredientRepository;
        this.posOrderRepository             = posOrderRepository;
        this.posProductRepository           = posProductRepository;
    }

    private String skuOf(Long productId) {
        if (productId == null) return "";
        return posProductRepository.findById(productId)
                .map(p -> p.getSku() != null ? p.getSku() : "")
                .orElse("");
    }

    // ════════════════════════════════════════════════════════════════
    // PUBLIC API
    // ════════════════════════════════════════════════════════════════

    public EInvoiceResult createRetailInvoice(PosOrder order) {
        return createRetailInvoice(order, null);
    }

    /** Khách lẻ, kèm EInvoiceStore để override templateCode/invoiceSeries + businessLocation*. */
    public EInvoiceResult createRetailInvoice(PosOrder order, EInvoiceStore store) {
        return createRetailInvoice(order, store, true);
    }

    public EInvoiceResult createRetailInvoice(PosOrder order, EInvoiceStore store,
                                              boolean includeVariantNote) {
        BuyerInfo buyer = BuyerInfo.builder()
                .buyerName("Bán cho người tiêu dùng")
                .buyerCode(POS_RETAIL_BUYER_CODE)
                .buyerNotGetInvoice("1")
                .build();
        CreateInvoiceRequest req = buildInvoiceRequest(order, buyer, store, includeVariantNote);
        return "USB_TOKEN".equals(config.getSignMode())
                ? issueInvoiceUsbToken(req)
                : issueInvoice(req, false);
    }

    public EInvoiceResult createBusinessInvoice(PosOrder order, BusinessBuyerInfo buyerInfo) {
        return createBusinessInvoice(order, buyerInfo, null);
    }

    public EInvoiceResult createBusinessInvoice(PosOrder order, BusinessBuyerInfo buyerInfo,
                                                EInvoiceStore store) {
        return createBusinessInvoice(order, buyerInfo, store, true);
    }

    public EInvoiceResult createBusinessInvoice(PosOrder order, BusinessBuyerInfo buyerInfo,
                                                EInvoiceStore store, boolean includeVariantNote) {
        // Phase #34.2 — buyerName (Tên người mua) lấy từ customer_name của đơn.
        // Khác buyerLegalName (Tên đơn vị = công ty). Nếu customer_name null →
        // không set buyerName (Viettel sẽ để trống field "Tên khách hàng" trên HĐ).
        String effectiveBuyerName = order.getCustomerName() != null
                && !order.getCustomerName().isBlank()
                ? order.getCustomerName().trim() : null;

        BuyerInfo buyer = BuyerInfo.builder()
                .buyerName(effectiveBuyerName)   // Phase #34.2 — tên khách mua
                .buyerLegalName(buyerInfo.getCompanyName())
                .buyerCode(POS_BUSINESS_BUYER_CODE)
                .buyerTaxCode(buyerInfo.getTaxCode())
                .buyerAddressLine(buyerInfo.getAddress())
                .buyerEmail(buyerInfo.getEmail())
                .buyerPhoneNumber(buyerInfo.getPhone())
                .buyerNotGetInvoice("0")
                .build();
        CreateInvoiceRequest req = buildInvoiceRequest(order, buyer, store, includeVariantNote);
        return "USB_TOKEN".equals(config.getSignMode())
                ? issueInvoiceUsbToken(req)
                : issueInvoice(req, false);
    }

    public EInvoiceResult createDraftInvoice(PosOrder order, BuyerInfo buyer) {
        return createDraftInvoice(order, buyer, null);
    }

    /** Nháp, kèm store (optional). */
    public EInvoiceResult createDraftInvoice(PosOrder order, BuyerInfo buyer, EInvoiceStore store) {
        return issueInvoice(buildInvoiceRequest(order, buyer, store), true);
    }

    // ────────────────────────────────────────────────────────────────
    // Entry point dùng chung — nhận sẵn CreateInvoiceRequest.
    // Cho phép nguồn khác (đơn sỉ/lẻ) tự build request rồi tái sử dụng
    // toàn bộ phần ký số / gọi API / xử lý lỗi ở đây.
    // ────────────────────────────────────────────────────────────────

    /** Phát hành hóa đơn từ request đã dựng sẵn (tự chọn HSM / USB token). */
    public EInvoiceResult issuePreparedInvoice(CreateInvoiceRequest req) {
        return "USB_TOKEN".equals(config.getSignMode())
                ? issueInvoiceUsbToken(req)
                : issueInvoice(req, false);
    }

    /** Lưu hóa đơn NHÁP (createOrUpdateInvoiceDraft) từ request đã dựng sẵn — không phát hành chính thức. */
    public EInvoiceResult issuePreparedDraft(CreateInvoiceRequest req) {
        return issueInvoice(req, true);
    }

    /**
     * Xem trước PDF (base64) từ request đã dựng sẵn.
     *
     * Dùng /InvoiceUtilsWS/createInvoiceDraftPreview — utility render preview
     * chuẩn của Viettel, HONOR sellerInfo (bao gồm sellerInfo.businessLocation*
     * theo Nghị định 68). Trước đây preview không hiện "Mã cửa hàng" / "Tên
     * cửa hàng" là do field sai tên (merchant* thay vì businessLocation*),
     * không phải do endpoint.
     */
    public String previewPreparedInvoice(CreateInvoiceRequest req) {
        String url = config.getBaseUrl()
                + "/InvoiceAPI/InvoiceUtilsWS/createInvoiceDraftPreview/"
                + config.getSupplierTaxCode();
        try {
            ResponseEntity<String> resp = restTemplate.exchange(
                    url, HttpMethod.POST,
                    new HttpEntity<>(req, buildHeaders()), String.class);
            JsonNode node = objectMapper.readTree(resp.getBody());
            if (node.has("fileToBytes")) return node.get("fileToBytes").asText();
            return resp.getBody();

        } catch (org.springframework.web.client.HttpStatusCodeException e) {
            // Viettel trả 4xx/5xx kèm body JSON mô tả lỗi → dịch sang tiếng Việt
            throw ViettelErrorTranslator.translate(
                    e.getResponseBodyAsString(), req.getGeneralInvoiceInfo(),
                    e.getStatusCode().value(), objectMapper);
        } catch (org.springframework.web.client.ResourceAccessException e) {
            throw ViettelErrorTranslator.unreachable(e);
        } catch (com.originaltaste.server.einvoice.EInvoiceException e) {
            throw e;
        } catch (Exception e) {
            log.error("[EInvoice] previewPreparedInvoice lỗi không xác định: {}", e.getMessage(), e);
            throw new com.originaltaste.server.einvoice.EInvoiceException(
                    com.originaltaste.server.einvoice.EInvoiceException.Kind.UNKNOWN,
                    "Không tạo được bản xem trước hóa đơn: " + e.getMessage(), null);
        }
    }

    /** Cấu hình dùng chung cho các service build request khác. */
    public ViettelEInvoiceConfig getConfig() {
        return config;
    }

    public String getInvoicePdfBase64(String invoiceNo) {
        return getInvoicePdfBase64(invoiceNo, null);
    }

    /**
     * @param templateCode mẫu số của chính hóa đơn đó. Bắt buộc truyền khi hệ thống
     *                     dùng nhiều dải (POS máy tính tiền vs bán sỉ/lẻ) — truyền sai
     *                     mẫu số thì Viettel không tìm thấy file. null → dùng mặc định.
     */
    public String getInvoicePdfBase64(String invoiceNo, String templateCode) {
        String url = config.getBaseUrl()
                + "/InvoiceAPI/InvoiceUtilsWS/getInvoiceRepresentationFile";
        GetFileRequest body = GetFileRequest.builder()
                .supplierTaxCode(config.getSupplierTaxCode())
                .invoiceNo(invoiceNo)
                .templateCode(templateCode != null && !templateCode.isBlank()
                        ? templateCode : config.getTemplateCode())
                .fileType("PDF")
                .build();
        try {
            ResponseEntity<GetFileResponse> resp = restTemplate.exchange(
                    url, HttpMethod.POST, new HttpEntity<>(body, buildHeaders()), GetFileResponse.class);
            GetFileResponse data = resp.getBody();
            if (data == null || data.getFileToBytes() == null) {
                log.warn("[EInvoice] getInvoicePdf: response rỗng invoiceNo={}", invoiceNo);
                return null;
            }
            return data.getFileToBytes();
        } catch (HttpClientErrorException e) {
            var ex = ViettelErrorTranslator.translate(
                    e.getResponseBodyAsString(), null, e.getStatusCode().value(), objectMapper);
            log.warn("[EInvoice] Không lấy được PDF ({}): {} | raw={}",
                    ex.getKind(), ex.getMessage(), ex.getRawDetail());
            throw ex;
        }
    }

    /**
     * 2026-12-18: Truy vấn hóa đơn ĐÃ PHÁT HÀNH theo transactionUuid (đồng bộ Cách A).
     * Dùng khi kế toán phát hành thủ công trên portal Viettel và đã cập nhật
     * transactionUuid thật vào order — hỏi Viettel để lấy số HĐ về.
     *
     * Trả Optional {invoiceNo, invoiceIssuedDate(Long|null), templateCode, invoiceSeries}
     * nếu đã phát hành; empty nếu chưa phát hành / không tìm thấy.
     *
     * LƯU Ý: schema response của Viettel có thể khác giữa các tài khoản — hàm bóc
     * nhiều tên field ứng viên và LOG raw response để tinh chỉnh nếu cần.
     */
    public java.util.Optional<Map<String, Object>> getIssuedInvoiceByTransactionUuid(String transactionUuid) {
        if (transactionUuid == null || transactionUuid.isBlank()) return java.util.Optional.empty();
        // 2026-12-18: Dùng ĐÚNG endpoint như bên Vé máy bay (VmbVinvoiceService —
        //   đã chạy ổn): searchInvoiceByTransactionUuid → trả { "result": [ {...} ] }.
        //   getInvoiceByTransactionUuid trước đó không lấy được nên đổi sang cái này.
        String url = config.getBaseUrl() + "/InvoiceAPI/InvoiceWS/searchInvoiceByTransactionUuid";
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("supplierTaxCode", config.getSupplierTaxCode());
        form.add("transactionUuid", transactionUuid);
        HttpHeaders headers = buildHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        headers.setAccept(java.util.List.of(MediaType.ALL));
        try {
            ResponseEntity<String> resp = restTemplate.exchange(
                    url, HttpMethod.POST, new HttpEntity<>(form, headers), String.class);
            String raw = resp.getBody();
            log.info("[EInvoice] searchInvoiceByTransactionUuid tx={} resp={}", transactionUuid,
                    raw == null ? "null" : raw.substring(0, Math.min(raw.length(), 1200)));
            if (raw == null || raw.isBlank()) return java.util.Optional.empty();
            JsonNode root = objectMapper.readTree(raw);

            // 1) Kiểu Vé máy bay: { "result": [ {...}, ... ] } — bỏ dòng còn "nháp".
            JsonNode result = root.get("result");
            if (result != null && result.isArray()) {
                for (JsonNode item : result) {
                    if (isDraftStatus(jsonText(item, "status"))) continue;
                    java.util.Optional<Map<String, Object>> out = buildIssuedMap(item);
                    if (out.isPresent()) return out;
                }
            }
            // 2) Dự phòng kiểu Spring Page: { data: { content: [ {...} ] } } / mảng / object.
            JsonNode inv = extractInvoiceNode(root);
            if (inv != null && !isDraftStatus(jsonText(inv, "status"))) {
                java.util.Optional<Map<String, Object>> out = buildIssuedMap(inv);
                if (out.isPresent()) return out;
            }
            return java.util.Optional.empty();
        } catch (org.springframework.web.client.HttpStatusCodeException e) {
            log.warn("[EInvoice] searchInvoiceByTransactionUuid tx={} HTTP {} body={}",
                    transactionUuid, e.getStatusCode().value(), e.getResponseBodyAsString());
            return java.util.Optional.empty();
        } catch (Exception e) {
            log.warn("[EInvoice] searchInvoiceByTransactionUuid tx={} lỗi: {}", transactionUuid, e.getMessage());
            return java.util.Optional.empty();
        }
    }

    /**
     * 2026-12-29 — Query trạng thái CQT (Cơ quan Thuế) của 1 hóa đơn đã phát
     * hành. Trả về map tối giản:
     *   {
     *     "cqtStatus": "ACCEPTED" | "PENDING" | "REJECTED" | "UNKNOWN",
     *     "cqtCode":   "<mã CQT nếu có, null nếu chưa cấp>",
     *     "rawStatus": "<text status Viettel trả, debug>"
     *   }
     *
     * Dựa trên searchInvoiceByTransactionUuid: field `status` chứa "Đã cấp mã"
     * / "Chờ cấp mã" / "Bị từ chối". Logic nhận dạng theo text (bỏ dấu).
     */
    public Map<String, Object> getInvoiceCqtStatus(String invoiceNo, String transactionUuid) {
        Map<String, Object> out = new LinkedHashMap<>();
        if ((invoiceNo == null || invoiceNo.isBlank())
                && (transactionUuid == null || transactionUuid.isBlank())) {
            out.put("cqtStatus", "UNKNOWN");
            return out;
        }
        try {
            String url = config.getBaseUrl() + "/InvoiceAPI/InvoiceWS/searchInvoiceByTransactionUuid";
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("supplierTaxCode", config.getSupplierTaxCode());
            if (transactionUuid != null && !transactionUuid.isBlank())
                form.add("transactionUuid", transactionUuid);
            HttpHeaders headers = buildHeaders();
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            headers.setAccept(java.util.List.of(MediaType.ALL));
            ResponseEntity<String> resp = restTemplate.exchange(
                    url, HttpMethod.POST, new HttpEntity<>(form, headers), String.class);
            String raw = resp.getBody();
            if (raw == null || raw.isBlank()) {
                out.put("cqtStatus", "UNKNOWN"); return out;
            }
            JsonNode root = objectMapper.readTree(raw);
            JsonNode invNode = null;
            JsonNode result = root.get("result");
            if (result != null && result.isArray() && result.size() > 0) invNode = result.get(0);
            if (invNode == null) invNode = extractInvoiceNode(root);
            if (invNode == null) { out.put("cqtStatus", "UNKNOWN"); return out; }

            String status = jsonText(invNode, "status", "invoiceStatus");
            String codeOfTax = jsonText(invNode, "codeOfTax", "cqtCode");
            out.put("rawStatus", status);
            out.put("cqtCode",   codeOfTax);
            out.put("cqtStatus", classifyCqtStatus(status, codeOfTax));
            return out;
        } catch (Exception e) {
            log.warn("[EInvoice] getInvoiceCqtStatus invoiceNo={} tx={} lỗi: {}",
                    invoiceNo, transactionUuid, e.getMessage());
            out.put("cqtStatus", "UNKNOWN");
            return out;
        }
    }

    private static String classifyCqtStatus(String status, String codeOfTax) {
        if (codeOfTax != null && !codeOfTax.isBlank()) return "ACCEPTED";
        if (status == null || status.isBlank()) return "UNKNOWN";
        String norm = java.text.Normalizer.normalize(status, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase();
        if (norm.contains("tu choi") || norm.contains("reject")) return "REJECTED";
        if (norm.contains("da cap ma") || norm.contains("accepted") || norm.contains("da phat hanh"))
            return "ACCEPTED";
        if (norm.contains("cho") || norm.contains("pending") || norm.contains("dang gui"))
            return "PENDING";
        return "UNKNOWN";
    }

    /** Bóc 1 node hóa đơn ĐÃ phát hành → {invoiceNo, invoiceIssuedDate(Long), templateCode, invoiceSeries}. */
    private java.util.Optional<Map<String, Object>> buildIssuedMap(JsonNode inv) {
        if (inv == null) return java.util.Optional.empty();
        String invoiceSeries = jsonText(inv, "invoiceSeri", "invoiceSeries", "serial", "serialNo", "invoiceSerial");
        String invoiceNo = jsonText(inv, "invoiceNo", "no");
        if (invoiceNo == null || invoiceNo.isBlank()) {                       // chỉ có số rời → ghép dải
            String num = jsonText(inv, "invoiceNumber", "number");            // "23"
            if (num != null && !num.isBlank() && invoiceSeries != null && !invoiceSeries.isBlank())
                invoiceNo = invoiceSeries + num;                             // "C26TOT" + "23"
        }
        if (invoiceNo == null || invoiceNo.isBlank()) return java.util.Optional.empty();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("invoiceNo", invoiceNo);
        // issueDate: epoch (kiểu VMB) hoặc chuỗi ISO (kiểu Page) → đều đưa về millis.
        Long issued = jsonLong(inv, "invoiceIssuedDate", "issuedDate", "invoiceIssueDate", "issueDate");
        if (issued == null) issued = jsonInstantMillis(inv, "issueDate", "originalIssueDate", "issueDateStr");
        out.put("invoiceIssuedDate", issued);
        out.put("templateCode", jsonText(inv, "templateCode", "templateNo"));
        out.put("invoiceSeries", invoiceSeries);
        return java.util.Optional.of(out);
    }

    /** status chứa "nháp" (bỏ dấu) → hóa đơn CHƯA phát hành. */
    private static boolean isDraftStatus(String status) {
        if (status == null || status.isBlank()) return false;
        String norm = java.text.Normalizer.normalize(status, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase();
        return norm.contains("nhap");
    }

    /**
     * 2026-12-18: Lấy node hóa đơn từ response Viettel, chịu được nhiều kiểu bọc:
     *   { data: { content: [ {..} ] } }  (Spring Page — tài khoản này)
     *   { result: { invoice: {..} } } | { data: {..} } | [ {..} ] | {..}
     */
    private static JsonNode extractInvoiceNode(JsonNode root) {
        if (root == null) return null;
        JsonNode[] bases = { root.get("result"), root.get("data"), root };
        for (JsonNode base : bases) {
            if (base == null || base.isNull()) continue;
            JsonNode content = base.get("content");               // Page.content[]
            if (content != null && content.isArray() && content.size() > 0) return content.get(0);
            JsonNode invoice = base.get("invoice");
            if (invoice != null && !invoice.isNull())
                return invoice.isArray() ? (invoice.size() > 0 ? invoice.get(0) : null) : invoice;
            if (base.isArray()) { if (base.size() > 0) return base.get(0); }
            else if (base.isObject() &&
                    (base.hasNonNull("invoiceNo") || base.hasNonNull("invoiceNumber") || base.hasNonNull("invoiceSeri")))
                return base;
        }
        return null;
    }

    /** Đổi field chuỗi ngày ISO-8601 (vd "2026-12-14T13:44:04Z") → epoch millis; null nếu không parse được. */
    private static Long jsonInstantMillis(JsonNode n, String... keys) {
        if (n == null) return null;
        for (String k : keys) {
            JsonNode v = n.get(k);
            if (v == null || !v.isTextual()) continue;
            String s = v.asText().trim();
            if (s.isEmpty()) continue;
            try { return java.time.Instant.parse(s).toEpochMilli(); } catch (Exception ignore) {}
            try { return java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli(); } catch (Exception ignore) {}
            try { return java.time.LocalDateTime.parse(s)
                    .atZone(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).toInstant().toEpochMilli(); } catch (Exception ignore) {}
        }
        return null;
    }
    private static String jsonText(JsonNode n, String... keys) {
        if (n == null) return null;
        for (String k : keys) { JsonNode v = n.get(k); if (v != null && v.isValueNode() && !v.asText().isBlank()) return v.asText(); }
        return null;
    }
    private static Long jsonLong(JsonNode n, String... keys) {
        if (n == null) return null;
        for (String k : keys) {
            JsonNode v = n.get(k);
            if (v != null && v.isNumber()) return v.asLong();
            if (v != null && v.isTextual()) { try { return Long.parseLong(v.asText().trim()); } catch (Exception ignore) {} }
        }
        return null;
    }

    /**
     * Xem trước PDF hóa đơn nháp (createInvoiceDraftPreview).
     * Trả về base64 PDF — không phát hành, không lưu DB.
     */
    public String previewInvoice(PosOrder order, BuyerInfo buyer) {
        return previewInvoice(order, buyer, null);
    }

    /** Preview, kèm store (optional). */
    public String previewInvoice(PosOrder order, BuyerInfo buyer, EInvoiceStore store) {
        return previewInvoice(order, buyer, store, true);
    }

    public String previewInvoice(PosOrder order, BuyerInfo buyer, EInvoiceStore store,
                                 boolean includeVariantNote) {
        return previewPreparedInvoice(buildInvoiceRequest(order, buyer, store, includeVariantNote));
    }

    public Map<String, Object> sendToCqt(String invoiceNo, String transactionId) {
//        String url = config.getBaseUrl()
//                + "/InvoiceAPI/InvoiceWS/sendInvoiceByTransactionUuid";
        String url = "https://api-vinvoice.viettel.vn/services/einvoiceapplication/api/InvoiceAPI/InvoiceWS/sendInvoiceByTransactionUuid";

        MultiValueMap<String, String> form =
                new LinkedMultiValueMap<>();
        form.add("supplierTaxCode", config.getSupplierTaxCode());
        if (transactionId != null) form.add("transactionUuid", transactionId);
        if (invoiceNo != null)     form.add("invoiceNo", invoiceNo);

        DateTimeFormatter iso = DateTimeFormatter.ISO_LOCAL_DATE;
        ZoneId vn = ZoneId.of("Asia/Ho_Chi_Minh");
        LocalDate today = LocalDate.now(vn);
        form.add("startDate", today.minusDays(1).format(iso));
        form.add("endDate",   today.plusDays(1).format(iso));

        HttpHeaders headers = buildHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        headers.setAccept(java.util.List.of(MediaType.ALL));

        log.info("[EInvoice] sendToCqt request: url={} | form={}", url, form);

        try {
            ResponseEntity<String> resp = restTemplate.exchange(
                    url, HttpMethod.POST,
                    new HttpEntity<>(form, headers), String.class);
            log.info("[EInvoice] sendToCqt response: {}", resp.getBody());
            JsonNode node = objectMapper.readTree(resp.getBody());

            int failCount = node.has("fail") ? node.get("fail").asInt(0) : 0;
            JsonNode errList = node.get("errorlist");
            if (failCount > 0 || (errList != null && errList.isArray() && !errList.isEmpty())) {
                String detail = "Viettel tu choi gui CQT";
                if (errList != null && errList.isArray() && !errList.isEmpty()) {
                    var first = errList.get(0);
                    String msg = first.has("detail") ? first.get("detail").asText()
                            : first.has("message") ? first.get("message").asText() : null;
                    if (msg != null && !msg.isBlank()) detail = msg;
                }
                if (detail != null && detail.contains("ACTION_INVALID")) {
                    log.info("[EInvoice] sendToCqt: HĐ {} đã ở trên CQT (phát hành đã tự gửi) — coi như đã gửi", invoiceNo);
                    Map<String, Object> ok = new LinkedHashMap<>();
                    ok.put("success", true);
                    ok.put("alreadySent", true);
                    ok.put("invoiceNo", invoiceNo);
                    ok.put("response", resp.getBody());
                    return ok;
                }
                throw new com.originaltaste.server.einvoice.EInvoiceException(
                        com.originaltaste.server.einvoice.EInvoiceException.Kind.UNKNOWN,
                        "Gui CQT that bai: " + detail, resp.getBody());
            }

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("success", true);
            result.put("invoiceNo", invoiceNo);
            result.put("response", resp.getBody());
            return result;
        } catch (com.originaltaste.server.einvoice.EInvoiceException e) {
            throw e;
        } catch (org.springframework.web.client.HttpStatusCodeException e) {
            var ex = ViettelErrorTranslator.translate(
                    e.getResponseBodyAsString(), null, e.getStatusCode().value(), objectMapper);
            log.warn("[EInvoice] sendToCqt rejected ({}): {} | raw={}",
                    ex.getKind(), ex.getMessage(), ex.getRawDetail());
            throw ex;
        } catch (org.springframework.web.client.ResourceAccessException e) {
            throw ViettelErrorTranslator.unreachable(e);
        } catch (Exception e) {
            log.error("[EInvoice] sendToCqt unknown error: {}", e.getMessage(), e);
            throw new com.originaltaste.server.einvoice.EInvoiceException(
                    com.originaltaste.server.einvoice.EInvoiceException.Kind.UNKNOWN,
                    "Khong gui duoc len co quan thue: " + e.getMessage(), null);
        }
    }

    public String getInvoiceXmlBase64(String invoiceNo) {
        return getInvoiceXmlBase64(invoiceNo, null);
    }

    public String getInvoiceXmlBase64(String invoiceNo, String templateCode) {
        String url = config.getBaseUrl()
                + "/InvoiceAPI/InvoiceUtilsWS/getInvoiceRepresentationFile";
        GetFileRequest body = GetFileRequest.builder()
                .supplierTaxCode(config.getSupplierTaxCode())
                .invoiceNo(invoiceNo)
                .templateCode(templateCode != null && !templateCode.isBlank()
                        ? templateCode : config.getTemplateCode())
                .fileType("XML")
                .build();
        ResponseEntity<GetFileResponse> resp = restTemplate.exchange(
                url, HttpMethod.POST, new HttpEntity<>(body, buildHeaders()), GetFileResponse.class);
        return Objects.requireNonNull(resp.getBody()).getFileToBytes();
    }

    public byte[] decodePdfBytes(String base64) {
        return Base64.getDecoder().decode(base64);
    }

    // ════════════════════════════════════════════════════════════════
    // PRIVATE — Auth (OAuth2)
    // ════════════════════════════════════════════════════════════════

    private String getAccessToken() {
        long now = System.currentTimeMillis();
        if (cachedToken.get() != null && now < tokenExpiresAt.get() - 60_000L) {
            return cachedToken.get();
        }
        return login();
    }

    private String login() {
        log.info("[EInvoice] Login Viettel: username={}", config.getUsername());

        // Viettel /auth/login: POST với body JSON { "username": "...", "password": "..." }
        // Content-Type: application/json (KHÔNG dùng Basic Auth cho endpoint này)
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        Map<String, String> body = new java.util.LinkedHashMap<>();
        body.put("username", config.getUsername());
        body.put("password", config.getPassword());

        try {
            ResponseEntity<String> resp = restTemplate.exchange(
                    config.getAuthUrl(), HttpMethod.POST,
                    new HttpEntity<>(body, headers), String.class);

            JsonNode json  = objectMapper.readTree(resp.getBody());
            String   token = json.path("access_token").asText(null);

            if (token == null || token.isBlank()) {
                throw new RuntimeException("Viettel login không trả về access_token: " + resp.getBody());
            }

            long expiresIn = json.path("expires_in").asLong(1200);
            cachedToken.set(token);
            tokenExpiresAt.set(System.currentTimeMillis() + expiresIn * 1000L);

            log.info("[EInvoice] Login thành công, hết hạn sau {}s", expiresIn);
            return token;

        } catch (HttpClientErrorException e) {
            log.error("[EInvoice] Login thất bại HTTP {}: {}", e.getStatusCode(), e.getResponseBodyAsString());
            throw new RuntimeException("Viettel login thất bại: " + e.getResponseBodyAsString());
        } catch (Exception e) {
            log.error("[EInvoice] Login error: {}", e.getMessage(), e);
            throw new RuntimeException("Viettel login error: " + e.getMessage());
        }
    }

    /**
     * Postman collection dùng Basic Auth cho tất cả invoice endpoints.
     * /auth/login chỉ dùng để lấy token nếu cần (hiện không dùng Bearer).
     */
    private HttpHeaders buildHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String creds   = config.getUsername() + ":" + config.getPassword();
        String encoded = Base64.getEncoder()
                .encodeToString(creds.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        headers.set("Authorization", "Basic " + encoded);
        return headers;
    }

    // ════════════════════════════════════════════════════════════════
    // PRIVATE — Build request
    // ════════════════════════════════════════════════════════════════

    private CreateInvoiceRequest buildInvoiceRequest(PosOrder order, BuyerInfo buyer) {
        return buildInvoiceRequest(order, buyer, (EInvoiceStore) null, true);
    }

    private CreateInvoiceRequest buildInvoiceRequest(PosOrder order, BuyerInfo buyer,
                                                     EInvoiceStore store) {
        return buildInvoiceRequest(order, buyer, store, true);
    }

    /**
     * Nếu `store` được truyền: dùng templateCode / invoiceSeries của store
     * (vd 1/002 — C26MOA cho CH số 1). Ký hiệu đã được bind sẵn với 1 địa
     * điểm kinh doanh bên vinvoice web config, Viettel tự lấy info địa điểm;
     * ta cũng kèm sellerInfo.businessLocation* để double check (API ưu tiên
     * hơn web config).
     *
     * Nếu `store` null: giữ hành vi cũ — fallback về pos-* trong application.yml.
     */
    private CreateInvoiceRequest buildInvoiceRequest(PosOrder order, BuyerInfo buyer,
                                                     EInvoiceStore store, boolean includeVariantNote) {
        String templateCode  = store != null ? store.getTemplateCode()  : config.templateCodeFor(true);
        String invoiceSeries = store != null ? store.getInvoiceSeries() : config.invoiceSeriesFor(true);
        if (store == null) {
            // 2026-11-28: đây chính là đường dẫn khiến hóa đơn ra ký hiệu C26MOT
            //   (giá trịpos-invoice-series trong application.yml) thay vì
            //   C26MOA/C26MOB — xảy ra khi FE không gửi businessLocationId.
            log.warn("[EInvoice] Đơn {} phát hành KHÔNG kèm cửa hàng (businessLocationId) "
                            + "→ dùng ký hiệu mặc định {}/{} trong application.yml. "
                            + "Kiểm tra lại dropdown chọn cửa hàng ở màn xuất hóa đơn.",
                    order.getOrderCode(), templateCode, invoiceSeries);
        }

        // Sinh transactionUuid NGAY TẠI build request. Lý do:
        //   - Đây là ID duy nhất gắn với hóa đơn — ta phải NẮM & LƯU vào DB,
        //     không dùng transactionID response (= hash) vì không thể dùng
        //     để tra cứu / gửi CQT sau này.
        //   - Cả USB_TOKEN flow lẫn HSM/draft flow dùng cùng UUID này.
        //   - USB flow sẽ KHÔNG sinh thêm UUID khác nữa (đã có sẵn ở generalInfo).
        String txUuid = java.util.UUID.randomUUID().toString();

        GeneralInvoiceInfo generalInfo = GeneralInvoiceInfo.builder()
                .invoiceType(config.invoiceTypeFor(true))
                .templateCode(templateCode)
                .invoiceSeries(invoiceSeries)
                .currencyCode("VND")
                .exchangeRate(1)
                .adjustmentType("1")
                .paymentStatus(true)
                .cusGetInvoiceRight(true)
                .invoiceIssuedDate(resolveIssuedDate(order, invoiceSeries))
                .transactionUuid(txUuid)
                .build();

        SellerInfo sellerInfo = buildSellerInfo(store);

        List<PaymentMethod> payments = List.of(
                PaymentMethod.builder()
                        .paymentMethod(mapPaymentMethodCode(order.getPaymentMethod()))
                        .paymentMethodName(mapPaymentMethod(order.getPaymentMethod()))
                        .build());

        CreateInvoiceRequest req = CreateInvoiceRequest.builder()
                .generalInvoiceInfo(generalInfo)
                .sellerInfo(sellerInfo)      // null khi không có store → NON_NULL loại khỏi body
                .buyerInfo(buyer)
                .payments(payments)
                .itemInfo(buildItemInfoList(order, includeVariantNote))
                .taxBreakdowns(buildTaxBreakdowns(order, includeVariantNote))
                .summarizeInfo(buildSummarizeInfo(order, includeVariantNote))
                .metadata(List.of(Metadata.builder()
                        .keyTag("invoiceNote")
                        .stringValue(order.getNote() != null ? order.getNote() : "")
                        .valueType("text")
                        .keyLabel("Ghi chú")
                        .build()))
                .build();

        if (store != null) {
            try {
                log.info("[EInvoice][Store={} series={}] body: {}",
                        store.getBusinessLocationCode(), invoiceSeries,
                        objectMapper.writeValueAsString(req));
            } catch (Exception ignore) {}
        }
        return req;
    }


    // ════════════════════════════════════════════════════════════════
    // THỜI ĐIỂM LẬP HÓA ĐƠN
    //
    // Hóa đơn máy tính tiền phải ghi thời điểm KẾT THÚC GIAO DỊCH, không phải
    // thời điểm bấm nút phát hành. Trước đây để null → Viettel tự lấy now(),
    // nên đơn bán lúc 13:05 mà 23:30 mới sync thì hóa đơn ghi 23:30.
    //
    // Hai ràng buộc của Viettel:
    //   INVOICE_ISSUED_DATE_OVER_CURRENT_TIME — không được vượt quá hiện tại.
    //   INVOICE_ISSUED_DATE_INVALID           — trong cùng 1 ký hiệu, số sau
    //                                           phải có thời điểm >= số trước.
    // ════════════════════════════════════════════════════════════════

    private static final java.time.ZoneId VN_ZONE = java.time.ZoneId.of("Asia/Ho_Chi_Minh");
    private static final java.time.format.DateTimeFormatter VN_DT =
            java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy");

    private static String formatVn(long epochMs) {
        return java.time.Instant.ofEpochMilli(epochMs).atZone(VN_ZONE).format(VN_DT);
    }

    private Long transactionTimeOf(PosOrder order) {
        return order.getCreatedAt();
    }

    private Long resolveIssuedDate(PosOrder order, String invoiceSeries) {
        Long ts = transactionTimeOf(order);

        if (ts == null || ts <= 0) {
            log.warn("[EInvoice] Đơn {} không có thời điểm giao dịch — để Viettel tự lấy giờ hiện tại.",
                    order.getOrderCode());
            return null;
        }

        long now = System.currentTimeMillis();
        if (ts > now) {
            log.warn("[EInvoice] Đơn {} có thời điểm giao dịch {} nằm ở tương lai — "
                            + "bỏ qua, để Viettel tự lấy giờ hiện tại.",
                    order.getOrderCode(), formatVn(ts));
            return null;
        }

        Long lastIssued = posOrderRepository.findMaxEInvoiceIssuedDateBySeries(
                invoiceSeries, order.getId() != null ? order.getId() : -1L);

        if (lastIssued != null && ts < lastIssued) {
            throw new com.originaltaste.server.einvoice.EInvoiceException(
                    com.originaltaste.server.einvoice.EInvoiceException.Kind.UNKNOWN,
                    "Đơn " + order.getOrderCode() + " giao dịch lúc " + formatVn(ts)
                            + " nhưng dải " + invoiceSeries + " đã có hóa đơn lập lúc "
                            + formatVn(lastIssued) + ". Trong cùng một ký hiệu, hóa đơn số sau "
                            + "phải có thời điểm lập không sớm hơn số trước, nên hãy phát hành "
                            + "các đơn theo đúng thứ tự thời gian giao dịch.",
                    null);
        }

        log.info("[EInvoice] Đơn {} — thời điểm lập hóa đơn = {} (dải {})",
                order.getOrderCode(), formatVn(ts), invoiceSeries);
        return ts;
    }

    /**
     * Build sellerInfo.businessLocation* từ EInvoiceStore.
     * Trả null nếu store không có đủ cả 3 field → @JsonInclude NON_NULL loại
     * sellerInfo khỏi body, Viettel lấy thông tin địa điểm từ web config bind
     * với invoiceSeries.
     */
    private SellerInfo buildSellerInfo(EInvoiceStore store) {
        if (store == null) return null;
        String code = store.getBusinessLocationCode();
        String name = store.getBusinessLocationName();
        String addr = store.getBusinessLocationAddress();
        if (code == null || code.isBlank() || name == null || name.isBlank()
                || addr == null || addr.isBlank()) {
            return null;
        }
        SellerInfo.SellerInfoBuilder b = SellerInfo.builder()
                .businessLocationCode(code.trim())
                .businessLocationName(name.trim())
                .businessLocationAddress(addr.trim());

        // 2027-01-01: Cửa hàng MOA / OT0001 → override STK + tên NH sang Techcombank.
        //   Viettel sẽ in STK này thay vì STK mặc định của dải.
        if (POS_STORES_TECHCOMBANK.contains(code.trim().toUpperCase())) {
            b.sellerBankAccount(TECHCOMBANK_ACCOUNT)
                    .sellerBankName(TECHCOMBANK_NAME);
        }
        return b.build();
    }

    // ════════════════════════════════════════════════════════════════
    // DÒNG HÀNG HÓA — nguồn dữ liệu CHUNG cho itemInfo / summarize / taxBreakdown
    //
    // Mỗi món 1 dòng, và MỖI ADDON 1 DÒNG RIÊNG.
    // Trước đây addon không xuất hiện trên hóa đơn, trong khi
    // order.finalAmount lại đã bao gồm tiền addon → tổng hóa đơn không khớp
    // tổng các dòng. Gom về 1 chỗ để 3 khối luôn nhất quán với nhau.
    // ════════════════════════════════════════════════════════════════

    /**
     * 1 dòng trên hóa đơn.
     * @param priceWithTax đơn giá ĐÃ gồm VAT (giá POS là giá inclusive)
     */
    /**
     * Phase #36 — thêm `unitName` (đơn vị tính trên HĐ).
     * Default "Phần". Món bán theo định lượng (looseSale) → "Kg" / "Lít" / ...
     * (xem resolveLineUnitAndQty).
     */
    private record InvLine(String name, BigDecimal quantity,
                           BigDecimal priceWithTax, int taxPct, String code,
                           String unitName) {
        /** Overload tiện: giữ signature cũ cho các chỗ không loose (default "Phần"). */
        InvLine(String name, BigDecimal quantity,
                BigDecimal priceWithTax, int taxPct, String code) {
            this(name, quantity, priceWithTax, taxPct, code, "Phần");
        }
    }

    /** Kết quả bóc VAT của 1 dòng. */
    private record LineAmounts(BigDecimal unitPriceNoTax, BigDecimal amountNoTax,
                               BigDecimal amountWithTax, BigDecimal taxAmount) {}

    private LineAmounts calcLineAmounts(BigDecimal priceWithTax, BigDecimal qty, int taxPct) {
        BigDecimal price = priceWithTax != null ? priceWithTax : BigDecimal.ZERO;
        BigDecimal q     = qty != null ? qty : BigDecimal.ONE;

        BigDecimal amountWithTax = price.multiply(q).setScale(0, RoundingMode.HALF_UP);

        if (taxPct <= 0) {
            BigDecimal unitZero = q.compareTo(BigDecimal.ZERO) > 0
                    ? amountWithTax.divide(q, 0, RoundingMode.HALF_UP)
                    : amountWithTax;
            return new LineAmounts(unitZero, amountWithTax, amountWithTax, BigDecimal.ZERO);
        }

        BigDecimal unitTax = price
                .multiply(BigDecimal.valueOf(taxPct))
                .divide(BigDecimal.valueOf(100 + taxPct), 10, RoundingMode.HALF_UP);

        BigDecimal taxAmount = unitTax.multiply(q).setScale(0, RoundingMode.HALF_UP);

        BigDecimal amountNoTax = amountWithTax.subtract(taxAmount);

        BigDecimal unitNoTax = q.compareTo(BigDecimal.ZERO) > 0
                ? amountNoTax.divide(q, 0, RoundingMode.HALF_UP)
                : amountNoTax;

        return new LineAmounts(unitNoTax, amountNoTax, amountWithTax, taxAmount);
    }

    /**
     * Dựng toàn bộ dòng hàng của đơn: món chính + các addon của nó.
     *
     * Addon dùng {@code addonPriceNet} (giá quán thực nhận) cho khớp với
     * {@code finalUnitPrice} của món chính — cả hai đều là giá net.
     * Addon ăn theo thuế suất của món cha, không có thuế suất riêng.
     * Addon trùng tên VÀ trùng giá trong cùng một món thì gộp làm 1 dòng.
     */
    private List<InvLine> buildInvoiceLines(PosOrder order) {
        return buildInvoiceLines(order, true);
    }

    private List<InvLine> buildInvoiceLines(PosOrder order, boolean includeVariantNote) {
        List<InvLine> lines = new ArrayList<>();

        boolean takeAway = order.getOrderSource() == OrderSource.TAKE_AWAY;

        // ── ĐƠN APP: hóa đơn dùng GIÁ BÁN GỐC (trước phí sàn) ──────────
        // Phí sàn là chi phí giữa quán và sàn, không liên quan đến khách.
        // Sàn sẽ xuất hóa đơn chi phí nền tảng riêng cho quán.
        // grossFactor = 1/(1-platformRate) → nhân vào giá net để lấy lại giá gốc.
        boolean isApp = order.getOrderSource() != null && order.getOrderSource().isApp();
        BigDecimal grossFactor = BigDecimal.ONE;
        if (isApp && order.getPlatformRate() != null
                && order.getPlatformRate().compareTo(BigDecimal.ZERO) > 0) {
            grossFactor = BigDecimal.ONE.divide(
                    BigDecimal.ONE.subtract(order.getPlatformRate()),
                    10, RoundingMode.HALF_UP);
        }

        for (PosOrderItem poi : order.getItems()) {
            int taxPct = poi.getVatPercent() != null
                    ? poi.getVatPercent() : config.getDefaultTaxPercent();

            // Hóa đơn chính CHỈ chứa item có giá cuối > 0.
            // Item giá 0 (khuyến mãi về 0 / tặng kèm) sẽ được xử lý ở hóa đơn tặng riêng
            // (buildGiftInvoiceLines) — xem flow "gift invoice" khi phát hành song song.
            BigDecimal finalUnitPrice = poi.getFinalUnitPrice();
            if (finalUnitPrice == null || finalUnitPrice.compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }

            // Giá hiển thị trên hóa đơn: đơn app → nhân grossFactor để lấy giá trước phí sàn
            BigDecimal invoiceUnitPrice = finalUnitPrice.multiply(grossFactor)
                    .setScale(0, RoundingMode.HALF_UP);

            // ── COMBO: tách thành nhiều dòng theo các lựa chọn CÓ GIÁ ──
            // Dòng chính của combo KHÔNG lên hóa đơn; thay bằng N dòng món lẻ
            // (phân bổ giá combo theo comboLinePrice, thuế theo từng nguyên liệu).
            // Lựa chọn giá 0/null (đi kèm, vd Salad) → bỏ qua.
            // Addon của combo vẫn lên dòng riêng theo cơ chế cũ (thuế = thuế combo cha).
            if (Boolean.TRUE.equals(poi.getIsCombo())) {
                List<InvLine> comboLines = buildComboLines(poi, grossFactor);
                if (!comboLines.isEmpty()) {
                    lines.addAll(comboLines);
                    lines.addAll(buildAddonLines(poi, taxPct, grossFactor));
                    continue;
                }
                // Không có lựa chọn nào có giá → fallback: xuất combo như 1 dòng thường.
            }

            // Phase #36 — món bán theo định lượng (looseSale): đơn vị trên HĐ
            //   = looseMainUnit (hoặc "Kg" nếu smallUnit là "Gr", "Lít" nếu
            //   smallUnit là "Ml"); số lượng = poi.quantity × looseQuantity
            //   đã quy về đơn vị chính; đơn giá = invoiceUnitPrice/looseQty.
            //
            //   Ví dụ: 1 khay Top Blade (0.5 Kg định lượng, giá 125.000đ)
            //     → unitName="Kg", qty=0.5, priceWithTax=250.000/Kg → total=125.000 ✓
            //   Món thường (không looseSale): unitName="Phần", qty=poi.quantity,
            //     priceWithTax=invoiceUnitPrice (giữ hành vi cũ).
            LoosePricing lp = resolveLineUnitAndQty(poi, invoiceUnitPrice);
            lines.add(new InvLine(
                    itemDisplayName(poi, includeVariantNote, takeAway),
                    lp.quantity,
                    lp.priceWithTax,
                    taxPct,
                    skuOf(poi.getProductId()),
                    lp.unitName));

            lines.addAll(buildAddonLines(poi, taxPct, grossFactor));
        }

        return lines;
    }

    /**
     * Phase #36 / #37 — Tính đơn vị + số lượng + đơn giá thực tế cho 1 dòng HĐ.
     *
     * Phát hiện 2 loại món bán theo định lượng:
     *   #36 Loose sale (cờ cứng poi.looseSale=true, từ pos_loose_sale_sheet.dart)
     *       → dùng poi.looseQuantity + poi.looseUnit / looseMainUnit.
     *   #37 Weight-adjusted (looseSale=false nhưng user chỉnh định lượng trong
     *       pos_weight_sheet.dart; cờ looseSale KHÔNG được set vì flow này
     *       chỉ update unitWeights của nguyên liệu, KHÔNG đi qua loose sheet)
     *       → detect bằng: đúng 1 ingredient non-addon, non-combo, có unitWeights
     *       non-empty. Đơn vị = ingredientUnit (snapshot từ PosIngredient.unit).
     *
     * Quy về đơn vị chính:
     *   - smallUnit "Gr" | "G"  → unit "Kg",  qty ÷ 1000
     *   - smallUnit "Ml"        → unit "Lít", qty ÷ 1000
     *   - else                  → unit = mainUnit (fallback smallUnit), qty giữ
     * qty cuối = qtyPerPortion × poi.quantity (số khay).
     * unitPrice cuối = invoiceUnitPrice × poi.quantity / qty cuối
     *   (ép tổng = invoiceUnitPrice × poi.quantity giống hành vi cũ).
     *
     * Non-loose + non-weight → ("Phần", poi.quantity, invoiceUnitPrice) — như cũ.
     */
    private record LoosePricing(String unitName, BigDecimal quantity, BigDecimal priceWithTax) {}

    private LoosePricing resolveLineUnitAndQty(PosOrderItem poi, BigDecimal invoiceUnitPrice) {
        final int qty = poi.getQuantity() != null ? poi.getQuantity() : 1;
        final BigDecimal qtyBd = BigDecimal.valueOf(qty);

        // ── Phase #36 / #42: cờ cứng looseSale (override xé lẻ) ────
        // Ưu tiên tuyệt đối looseUnit (= "Kg") cho HĐ, KHÔNG fallback về
        // looseMainUnit (= "Túi") — vì user cố ý bán theo định lượng Kg.
        // Phase #42 bug: trước đây truyền (looseUnit, looseMainUnit) vào
        // buildLoosePricing → fallback branch chọn mainUnit "Túi" → ra sai.
        if (Boolean.TRUE.equals(poi.getLooseSale())
                && poi.getLooseQuantity() != null
                && poi.getLooseQuantity().signum() > 0) {
            String u = poi.getLooseUnit();
            if (u == null || u.isBlank()) u = "Kg";   // fallback cuối
            return buildLoosePricing(qtyBd, invoiceUnitPrice,
                    poi.getLooseQuantity(), u, u);
        }

        // ── Phase #42: weight-aware detection ─────────────────────
        // Tìm NL chính duy nhất (non-addon, không combo). Có 3 trường hợp:
        //   1) unitWeights populated (user override xé lẻ qua weight sheet)
        //      → HĐ: "Kg, sum(unitWeights)"  (loose unit, fallback Kg)
        //   2) NL có loose_unit set (NL bán theo định lượng) nhưng user KHÔNG
        //      override → đơn 1 khay giá nguyên
        //      → HĐ: "Túi (main unit), poi.quantity"
        //   3) NL không có loose_unit (bán nguyên không bao giờ xé lẻ)
        //      → HĐ: "Phần, poi.quantity"  (như cũ)
        if (!Boolean.TRUE.equals(poi.getIsCombo())
                && poi.getSelectedIngredients() != null
                && !poi.getSelectedIngredients().isEmpty()) {
            PosOrderItemIngredient mainIng = null;
            int mainCount = 0;
            for (PosOrderItemIngredient si : poi.getSelectedIngredients()) {
                if (si.getAddonPriceSnapshot() != null) continue;  // skip addon
                mainIng = si;
                mainCount++;
                if (mainCount > 1) break;
            }
            if (mainCount == 1) {
                boolean hasUnitWeights = mainIng.getUnitWeights() != null
                        && !mainIng.getUnitWeights().isEmpty();
                String looseU = mainIng.getIngredientLooseUnit();
                String mainU  = mainIng.getIngredientUnit();

                if (hasUnitWeights) {
                    // Case 1: Override xé lẻ → đơn vị bán lẻ (Kg)
                    BigDecimal totalWeight = mainIng.getUnitWeights().stream()
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
                    String ingUnit;
                    if (looseU != null && !looseU.isBlank() && isWeightUnit(looseU)) {
                        ingUnit = looseU.trim();
                    } else if (mainU != null && !mainU.isBlank() && isWeightUnit(mainU)) {
                        ingUnit = mainU.trim();
                    } else {
                        ingUnit = "Kg";   // fallback
                    }
                    if (totalWeight.signum() > 0) {
                        return buildLoosePricing(BigDecimal.ONE,
                                invoiceUnitPrice.multiply(qtyBd),
                                totalWeight, ingUnit, ingUnit);
                    }
                } else if (looseU != null && !looseU.isBlank()
                        && mainU != null && !mainU.isBlank()) {
                    // Case 2: NL bán lẻ nhưng chưa override → main unit (Túi)
                    return new LoosePricing(mainU.trim(), qtyBd, invoiceUnitPrice);
                }
                // Case 3: fall-through về "Phần" mặc định
            }
        }

        return new LoosePricing("Phần", qtyBd, invoiceUnitPrice);
    }

    /** Đơn vị cân-đong (có thể đổi Gr→Kg, Ml→Lít trong buildLoosePricing). */
    private static boolean isWeightUnit(String u) {
        if (u == null) return false;
        String s = u.trim();
        return "Kg".equalsIgnoreCase(s) || "Gr".equalsIgnoreCase(s)
                || "G".equalsIgnoreCase(s)
                || "Lít".equalsIgnoreCase(s) || "Lit".equalsIgnoreCase(s)
                || "Ml".equalsIgnoreCase(s);
    }

    private LoosePricing buildLoosePricing(BigDecimal qtyBd, BigDecimal invoiceUnitPrice,
                                           BigDecimal perPortion,
                                           String smallUnitRaw, String mainUnitRaw) {
        final String smallUnit = smallUnitRaw != null ? smallUnitRaw.trim() : "";
        final String mainUnit  = mainUnitRaw  != null ? mainUnitRaw.trim()  : "";

        String resolvedUnit;
        BigDecimal resolvedPerPortion;
        if ("Gr".equalsIgnoreCase(smallUnit) || "G".equalsIgnoreCase(smallUnit)) {
            resolvedUnit = "Kg";
            resolvedPerPortion = perPortion.divide(BigDecimal.valueOf(1000), 3, RoundingMode.HALF_UP);
        } else if ("Ml".equalsIgnoreCase(smallUnit)) {
            resolvedUnit = "Lít";
            resolvedPerPortion = perPortion.divide(BigDecimal.valueOf(1000), 3, RoundingMode.HALF_UP);
        } else {
            resolvedUnit = !mainUnit.isEmpty() ? mainUnit
                    : (!smallUnit.isEmpty() ? smallUnit : "Phần");
            resolvedPerPortion = perPortion;
        }

        BigDecimal totalQty = resolvedPerPortion.multiply(qtyBd).stripTrailingZeros();
        if (totalQty.scale() < 0) totalQty = totalQty.setScale(0);

        BigDecimal totalAmount = invoiceUnitPrice.multiply(qtyBd)
                .setScale(0, RoundingMode.HALF_UP);
        BigDecimal pricePerUnit = totalQty.signum() > 0
                ? totalAmount.divide(totalQty, 0, RoundingMode.HALF_UP)
                : invoiceUnitPrice;

        return new LoosePricing(resolvedUnit, totalQty, pricePerUnit);
    }

    /**
     * Tách 1 dòng combo thành các dòng món lẻ cho hóa đơn.
     *
     * P = finalUnitPrice × quantity (giá khách trả cho combo, đã gồm thuế).
     * Trọng số mỗi lựa chọn = comboLinePrice × selectedCount.
     * allocated_i = P × w_i / Σw, làm tròn tới đồng, bù phần dư vào dòng trọng số
     * lớn nhất để Σ = P tuyệt đối. Thuế mỗi dòng = comboVatPercent (snapshot của NL).
     */
    private List<InvLine> buildComboLines(PosOrderItem poi, BigDecimal grossFactor) {
        List<PosOrderItemIngredient> sel = poi.getSelectedIngredients();
        if (sel == null || sel.isEmpty()) return Collections.emptyList();

        // Chỉ các lựa chọn có comboLinePrice > 0 mới ra dòng hóa đơn.
        List<PosOrderItemIngredient> priced = new ArrayList<>();
        for (PosOrderItemIngredient si : sel) {
            if (si.getComboLinePrice() != null
                    && si.getComboLinePrice().compareTo(BigDecimal.ZERO) > 0) {
                priced.add(si);
            }
        }
        if (priced.isEmpty()) return Collections.emptyList();

        int n = priced.size();
        BigDecimal orderQty = BigDecimal.valueOf(
                poi.getQuantity() != null ? poi.getQuantity() : 1);

        // ── Bước 1: tính giá trực tiếp (comboLinePrice × selectedCount × orderQty)
        //    rồi nhân grossFactor cho đơn app ──────────────────────────────
        BigDecimal[] direct = new BigDecimal[n];
        BigDecimal sumDirect = BigDecimal.ZERO;
        for (int i = 0; i < n; i++) {
            PosOrderItemIngredient si = priced.get(i);
            int cnt = si.getSelectedCount() != null && si.getSelectedCount() > 0
                    ? si.getSelectedCount() : 1;
            direct[i] = si.getComboLinePrice()
                    .multiply(BigDecimal.valueOf(cnt))
                    .multiply(orderQty)
                    .multiply(grossFactor)
                    .setScale(0, RoundingMode.HALF_UP);
            sumDirect = sumDirect.add(direct[i]);
        }

        // Giá bán combo thực tế: ưu tiên basePrice (giá gốc trước phí sàn) để
        // tránh lỗi làm tròn khi reverse grossFactor (ví dụ 601.880 / 0.6695
        // = 899.000,75 → bị lệch 1đ thành 899.001). basePrice là giá gốc
        // đã được lưu trước khi trừ phí sàn, nên dùng trực tiếp sẽ khớp tuyệt đối.
        BigDecimal P;
        if (poi.getBasePrice() != null && poi.getBasePrice().compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal unit = poi.getBasePrice();
            Integer disc = poi.getDiscountPercent();
            if (disc != null && disc > 0) {
                unit = unit.multiply(BigDecimal.valueOf(100 - disc))
                        .divide(BigDecimal.valueOf(100), 10, RoundingMode.HALF_UP);
            }
            P = unit.multiply(orderQty).setScale(0, RoundingMode.HALF_UP);
        } else {
            P = (poi.getFinalUnitPrice() != null ? poi.getFinalUnitPrice() : BigDecimal.ZERO)
                    .multiply(orderQty)
                    .multiply(grossFactor)
                    .setScale(0, RoundingMode.HALF_UP);
        }

        // ── Bước 2: gộp các ingredient cùng comboInvoiceGroup ────────────
        List<InvLine> out = new ArrayList<>();

        // Dòng riêng lẻ (không thuộc nhóm)
        for (int i = 0; i < n; i++) {
            PosOrderItemIngredient si = priced.get(i);
            String grp = si.getComboInvoiceGroup();
            if (grp != null && !grp.isBlank()) continue;

            int cnt = si.getSelectedCount() != null && si.getSelectedCount() > 0
                    ? si.getSelectedCount() : 1;
            int totalCnt = cnt * (poi.getQuantity() != null ? poi.getQuantity() : 1);
            int taxPct = si.getComboVatPercent() != null
                    ? si.getComboVatPercent() : config.getDefaultTaxPercent();
            BigDecimal unitWithTax = direct[i].divide(
                    BigDecimal.valueOf(totalCnt), 0, RoundingMode.HALF_UP);
            out.add(new InvLine(
                    si.getIngredientName(),
                    BigDecimal.valueOf(totalCnt),
                    unitWithTax,
                    taxPct,
                    ""));
        }

        // Nhóm: gộp theo (groupName.trim(), taxPct)
        Map<String, BigDecimal> groupAlloc = new LinkedHashMap<>();
        Map<String, Integer> groupTax = new LinkedHashMap<>();
        Map<String, Integer> groupOverrideQty = new LinkedHashMap<>();  // comboInvoiceGroupQty
        Map<String, Integer> groupSumSelectedCnt = new LinkedHashMap<>();  // sum(selectedCount)
        Map<String, Integer> groupMemberCount = new LinkedHashMap<>();  // số ingredient trong nhóm
        for (int i = 0; i < n; i++) {
            PosOrderItemIngredient si = priced.get(i);
            String grp = si.getComboInvoiceGroup();
            if (grp == null || grp.isBlank()) continue;

            int cnt = si.getSelectedCount() != null && si.getSelectedCount() > 0
                    ? si.getSelectedCount() : 1;
            int taxPct = si.getComboVatPercent() != null
                    ? si.getComboVatPercent() : config.getDefaultTaxPercent();
            String key = grp.trim() + "||" + taxPct;
            groupAlloc.merge(key, direct[i], BigDecimal::add);
            groupTax.putIfAbsent(key, taxPct);
            groupMemberCount.merge(key, 1, Integer::sum);
            groupSumSelectedCnt.merge(key, cnt, Integer::sum);
            if (!groupOverrideQty.containsKey(key)
                    && si.getComboInvoiceGroupQty() != null
                    && si.getComboInvoiceGroupQty() > 0) {
                groupOverrideQty.put(key, si.getComboInvoiceGroupQty());
            }
        }
        int oQty = poi.getQuantity() != null ? poi.getQuantity() : 1;
        for (var entry : groupAlloc.entrySet()) {
            String key = entry.getKey();
            String groupName = key.substring(0, key.lastIndexOf("||"));
            int taxPct = groupTax.get(key);
            BigDecimal totalPrice = entry.getValue();
            // Quy tắc qty:
            //   - comboInvoiceGroupQty > 0: dùng override (nhóm fixed, merge cố định)
            //   - override vắng mặt hoặc = 0: dùng tổng selectedCount thực tế
            //     (áp dụng cho cả biến thể cho chọn SL và nhóm 1 ingredient)
            int gQty;
            if (groupOverrideQty.containsKey(key)) {
                gQty = groupOverrideQty.get(key) * oQty;
            } else {
                gQty = groupSumSelectedCnt.getOrDefault(key, 1) * oQty;
            }
            BigDecimal unitPrice = gQty <= 1
                    ? totalPrice
                    : totalPrice.divide(BigDecimal.valueOf(gQty), 0, RoundingMode.HALF_UP);
            out.add(new InvLine(
                    groupName,
                    BigDecimal.valueOf(gQty),
                    unitPrice,
                    taxPct,
                    ""));
        }

        // ── Bước 3: Scale từng dòng theo tỷ lệ P/sumLines để tổng = P ──
        //    (Viettel từ chối dòng âm, nên không thể thêm dòng "Chiết khấu combo")
        //    Chiến lược: chọn 1 dòng "catcher" (ưu tiên dòng qty=1 lớn nhất) để
        //    ôm phần dư làm tròn, đảm bảo tổng = P tuyệt đối.
        BigDecimal lineSum = BigDecimal.ZERO;
        BigDecimal[] lineAmt = new BigDecimal[out.size()];
        for (int i = 0; i < out.size(); i++) {
            lineAmt[i] = out.get(i).priceWithTax().multiply(out.get(i).quantity())
                    .setScale(0, RoundingMode.HALF_UP);
            lineSum = lineSum.add(lineAmt[i]);
        }
        if (lineSum.signum() > 0 && lineSum.compareTo(P) != 0) {
            // Chọn catcherIdx: ưu tiên dòng có qty=1 và amount lớn nhất
            // (fallback: dòng có qty nhỏ nhất)
            int catcherIdx = -1;
            for (int i = 0; i < out.size(); i++) {
                if (out.get(i).quantity().compareTo(BigDecimal.ONE) == 0) {
                    if (catcherIdx < 0 || lineAmt[i].compareTo(lineAmt[catcherIdx]) > 0) {
                        catcherIdx = i;
                    }
                }
            }
            if (catcherIdx < 0) {
                catcherIdx = 0;
                for (int i = 1; i < out.size(); i++) {
                    if (out.get(i).quantity().compareTo(out.get(catcherIdx).quantity()) < 0) {
                        catcherIdx = i;
                    }
                }
            }

            // Phân bổ P theo tỷ lệ cho mọi dòng TRỪ catcher
            BigDecimal allocated = BigDecimal.ZERO;
            for (int i = 0; i < out.size(); i++) {
                if (i == catcherIdx) continue;
                InvLine l = out.get(i);
                BigDecimal newAmt = P.multiply(lineAmt[i])
                        .divide(lineSum, 0, RoundingMode.HALF_UP);
                BigDecimal q = l.quantity();
                BigDecimal newUnit = q.compareTo(BigDecimal.ZERO) > 0
                        ? newAmt.divide(q, 0, RoundingMode.HALF_UP)
                        : newAmt;
                out.set(i, new InvLine(l.name(), q, newUnit, l.taxPct(), l.code()));
                // Cộng số tiền THỰC TẾ sau khi round qua unit × qty
                allocated = allocated.add(newUnit.multiply(q)
                        .setScale(0, RoundingMode.HALF_UP));
            }

            // Catcher ôm toàn bộ phần còn lại → tổng = P tuyệt đối
            InvLine cl = out.get(catcherIdx);
            BigDecimal catcherAmt = P.subtract(allocated);
            BigDecimal catcherQty = cl.quantity();
            BigDecimal catcherUnit;
            if (catcherQty.compareTo(BigDecimal.ONE) == 0) {
                catcherUnit = catcherAmt;  // qty=1: chính xác tuyệt đối
            } else if (catcherQty.compareTo(BigDecimal.ZERO) > 0) {
                catcherUnit = catcherAmt.divide(catcherQty, 0, RoundingMode.HALF_UP);
            } else {
                catcherUnit = catcherAmt;
            }
            out.set(catcherIdx, new InvLine(
                    cl.name(), catcherQty, catcherUnit, cl.taxPct(), cl.code()));
        }

        return out;
    }

    private static final Set<String> PAPER_BOX_CATEGORIES = Set.of(
            "no bun", "hotdogs", "sausages", "burger", "pasta", "combo");

    private static final String PAPER_BOX_NOTE = "xuất giao đi kèm hộp giấy";

    private boolean needsPaperBox(PosOrderItem poi, boolean takeAway) {
        if (!takeAway) return false;
        String cat = poi.getCategoryName();
        if (cat == null) return false;
        return PAPER_BOX_CATEGORIES.contains(cat.trim().toLowerCase());
    }

    private String itemDisplayName(PosOrderItem poi, boolean includeVariantNote, boolean takeAway) {
        String base = poi.getProductName();

        List<String> parts = new ArrayList<>();

        if (includeVariantNote
                && !Boolean.TRUE.equals(poi.getLooseSale())
                && poi.getSelectedIngredients() != null) {
            int qty = (poi.getQuantity() != null && poi.getQuantity() > 0) ? poi.getQuantity() : 1;
            Map<Long, Boolean> selectableCache = new HashMap<>();
            for (var si : poi.getSelectedIngredients()) {
                if (si.getAddonPriceSnapshot() != null) continue;
                if (!isSelectableGroup(si.getVariantId(), selectableCache)) continue;

                int total = si.getSelectedCount() != null ? si.getSelectedCount() : 0;
                if (total <= 0) continue;

                int perUnit = total / qty;
                if (perUnit <= 0) perUnit = total;

                String name = si.getIngredientName() != null ? si.getIngredientName().trim() : "";
                if (name.isEmpty()) continue;

                parts.add(name + " x" + perUnit);
            }
        }

        if (needsPaperBox(poi, takeAway)) parts.add(PAPER_BOX_NOTE);

        return parts.isEmpty() ? base : base + " (" + String.join(", ", parts) + ")";
    }

    private boolean isSelectableGroup(Long variantId, Map<Long, Boolean> cache) {
        if (variantId == null) return true;
        Boolean cached = cache.get(variantId);
        if (cached != null) return cached;
        boolean selectable = posVariantRepository.findById(variantId)
                .map(v -> {
                    int min = v.getMinSelect() != null ? v.getMinSelect() : 1;
                    return posVariantIngredientRepository.countByVariant(v) > min;
                })
                .orElse(true);
        cache.put(variantId, selectable);
        return selectable;
    }

    /** Các dòng addon của 1 món. Rỗng nếu món không có addon. */
    private List<InvLine> buildAddonLines(PosOrderItem poi, int taxPct, BigDecimal grossFactor) {
        if (poi.getSelectedIngredients() == null || poi.getSelectedIngredients().isEmpty())
            return Collections.emptyList();

        // key = tên + giá → cùng tên khác giá vẫn tách dòng (giá addon có thể
        // được set riêng theo từng món). value = [số lượng, đơn giá]
        Map<String, BigDecimal[]> merged = new LinkedHashMap<>();

        for (var si : poi.getSelectedIngredients()) {
            // Chỉ nguyên liệu thuộc nhóm addon mới có addonPriceSnapshot
            if (si.getAddonPriceSnapshot() == null) continue;

            BigDecimal priceRaw = si.getAddonPriceNet() != null
                    ? si.getAddonPriceNet() : si.getAddonPriceSnapshot();
            if (priceRaw == null || priceRaw.signum() <= 0) continue;   // addon tặng kèm → không lên hóa đơn
            // Đơn app: nhân grossFactor để lấy giá addon trước phí sàn
            final BigDecimal price = priceRaw.multiply(grossFactor).setScale(0, RoundingMode.HALF_UP);

            int count = si.getSelectedCount() != null ? si.getSelectedCount() : 0;
            if (count <= 0) continue;

            String name = si.getIngredientName() != null
                    ? si.getIngredientName().trim() : "Món thêm";

            String key = name + "|" + price.stripTrailingZeros().toPlainString();
            BigDecimal[] agg = merged.computeIfAbsent(key,
                    k -> new BigDecimal[]{BigDecimal.ZERO, price});
            agg[0] = agg[0].add(BigDecimal.valueOf(count));
        }

        List<InvLine> result = new ArrayList<>();
        for (Map.Entry<String, BigDecimal[]> e : merged.entrySet()) {
            String name = e.getKey().substring(0, e.getKey().lastIndexOf('|'));
            result.add(new InvLine(name, e.getValue()[0], e.getValue()[1], taxPct, ""));
        }
        return result;
    }

    // ════════════════════════════════════════════════════════════════

    /**
     * Tổng "chiết khấu cấp item" (10% / 20% / 100% / app discount) đã BAKED vào
     * finalUnitPrice của từng item. Dùng để trừ ra khỏi order.discountAmount
     * trước khi hiển thị chiết khấu rời trên hóa đơn chính — tránh trừ 2 lần
     * (lần 1: finalUnitPrice đã giảm; lần 2: dòng "Chiết khấu" ở cuối).
     */
    private BigDecimal computeItemLevelDiscount(PosOrder order) {
        BigDecimal total = BigDecimal.ZERO;
        if (order.getItems() == null) return total;
        for (PosOrderItem poi : order.getItems()) {
            BigDecimal def   = poi.getDefaultPrice()   != null ? poi.getDefaultPrice()   : BigDecimal.ZERO;
            BigDecimal fin   = poi.getFinalUnitPrice() != null ? poi.getFinalUnitPrice() : BigDecimal.ZERO;
            BigDecimal diff  = def.subtract(fin).max(BigDecimal.ZERO);
            total = total.add(diff.multiply(BigDecimal.valueOf(poi.getQuantity())));
        }
        return total;
    }

    /**
     * Dòng hóa đơn sau khi ĐÃ phân bổ chiết khấu rời vào từng dòng (VAT tính trên net).
     * Phase #36 — thêm `unitName` (lấy từ InvLine, default "Phần").
     */
    private record CalcedLine(String name, String code, BigDecimal quantity, int taxPct,
                              BigDecimal unitPriceNoTax, BigDecimal amountNoTax,
                              BigDecimal amountWithTax, BigDecimal taxAmount,
                              String unitName) {}

    // ════════════════════════════════════════════════════════════════
    // 2026-12-30 (Phase #2 · ý #1) — CHỐNG LỆCH LÀM TRÒN
    // Bảo đảm MỌI dòng hóa đơn luôn thoả:
    //     đơn giá (chưa thuế) × số lượng = thành tiền (chưa thuế)
    //     thành tiền gồm thuế          = thành tiền chưa thuế + tiền thuế
    // và (tuỳ chọn) ép TỔNG gồm thuế = targetWithTax bằng cách "trừ vào đơn
    // giá" của 1 dòng catcher — đúng yêu cầu "nếu lệch thì trừ vào đơn giá".
    // ════════════════════════════════════════════════════════════════

    /** Dựng lại 1 dòng từ ĐƠN GIÁ chưa thuế làm chuẩn → amount = unit × qty. */
    private CalcedLine recomputeFromUnitNoTax(CalcedLine c, BigDecimal unitNoTax) {
        BigDecimal q = c.quantity() != null ? c.quantity() : BigDecimal.ONE;
        BigDecimal amountNoTax = unitNoTax.multiply(q);                 // CHÍNH XÁC theo định nghĩa
        int pct = c.taxPct();
        BigDecimal tax = pct > 0
                ? amountNoTax.multiply(BigDecimal.valueOf(pct))
                .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        BigDecimal withTax = amountNoTax.add(tax);
        return new CalcedLine(c.name(), c.code(), q, pct,
                unitNoTax, amountNoTax, withTax, tax, c.unitName());
    }

    /**
     * Ép identity cho từng dòng; nếu targetWithTax != null thì cố ép Σ(gồm
     * thuế) = targetWithTax bằng cách chỉnh ĐƠN GIÁ của 1 dòng catcher (ưu
     * tiên dòng qty=1 để khớp tuyệt đối). Trả danh sách dòng đã chuẩn hoá.
     *
     * LƯU Ý: tổng cuối cùng LUÔN = Σ dòng sau chuẩn hoá (nguồn sự thật duy
     * nhất). buildSummarizeInfo đọc lại chính các dòng này nên không bao giờ
     * lệch giữa dòng và tổng.
     */
    private List<CalcedLine> enforceExactLines(List<CalcedLine> in, BigDecimal targetWithTax) {
        if (in == null || in.isEmpty()) return in;

        List<CalcedLine> out = new ArrayList<>(in.size());
        for (CalcedLine c : in) out.add(recomputeFromUnitNoTax(c, c.unitPriceNoTax()));

        if (targetWithTax == null || targetWithTax.signum() <= 0) return out;

        BigDecimal sum = BigDecimal.ZERO;
        for (CalcedLine c : out) sum = sum.add(c.amountWithTax());
        BigDecimal drift = targetWithTax.subtract(sum);
        if (drift.signum() == 0) return out;

        int idx = pickCatcherIndex(out);
        if (idx < 0) return out;
        CalcedLine catcher = out.get(idx);
        int pct = catcher.taxPct();
        BigDecimal q = catcher.quantity() != null ? catcher.quantity() : BigDecimal.ONE;

        // Phase #11 — Ép Σ gồm thuế = targetWithTax TUYỆT ĐỐI (= số khách trả trên
        // app). Dồn TOÀN BỘ phần thiếu/dư vào THÀNH TIỀN gồm thuế của 1 dòng
        // catcher: thành tiền mới = cũ + lệch → Σ khớp target. Tách lại chưa thuế
        // (làm tròn nguyên đồng) + thuế = phần còn lại.
        //
        // Cách cũ chỉ chỉnh đơn giá NGUYÊN đồng nên với qty>1 bước nhảy là
        // qty×(1+thuế%) → không bù nổi 1đ, gây lệch (vd 887.999 thay vì 888.000).
        // Ở đây đơn giá dòng catcher cho phép SỐ LẺ để giữ amount = đơn giá × SL
        // mà tổng vẫn đúng tuyệt đối.
        BigDecimal newWithTax = catcher.amountWithTax().add(drift);
        if (newWithTax.signum() < 0) newWithTax = BigDecimal.ZERO;
        BigDecimal newNoTax = pct > 0
                ? newWithTax.multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(100 + pct), 0, RoundingMode.HALF_UP)
                : newWithTax;
        BigDecimal newTax = newWithTax.subtract(newNoTax);
        BigDecimal newUnit = q.compareTo(BigDecimal.ZERO) > 0
                ? newNoTax.divide(q, 2, RoundingMode.HALF_UP) : newNoTax;

        out.set(idx, new CalcedLine(catcher.name(), catcher.code(), q, pct,
                newUnit, newNoTax, newWithTax, newTax, catcher.unitName()));
        return out;
    }

    /** Chọn dòng catcher: ưu tiên qty=1, rồi qty nhỏ nhất, rồi amount lớn nhất. */
    private int pickCatcherIndex(List<CalcedLine> lines) {
        int qtyOne = -1, minQty = -1, maxAmt = -1;
        for (int i = 0; i < lines.size(); i++) {
            CalcedLine c = lines.get(i);
            BigDecimal q = c.quantity() != null ? c.quantity() : BigDecimal.ONE;
            if (q.compareTo(BigDecimal.ONE) == 0) {
                if (qtyOne < 0 || c.amountWithTax().compareTo(lines.get(qtyOne).amountWithTax()) > 0)
                    qtyOne = i;
            }
            if (minQty < 0 || q.compareTo(lines.get(minQty).quantity()) < 0) minQty = i;
            if (maxAmt < 0 || c.amountWithTax().compareTo(lines.get(maxAmt).amountWithTax()) > 0)
                maxAmt = i;
        }
        if (qtyOne >= 0) return qtyOne;
        if (minQty >= 0) return minQty;
        return maxAmt;
    }

    /**
     * Phase #12 — Viettel CHỈ chấp nhận tối đa 2 chữ số thập phân cho số lượng &
     * đơn giá. Chuẩn hóa 1 giá trị về ≤2 số lẻ (HALF_UP), bỏ số 0 thừa và tránh
     * scale âm (để JSON không ra dạng 1.772E+4). Thành tiền vẫn gửi nguyên đồng
     * nên TỔNG không đổi.
     */
    private static BigDecimal to2Decimals(BigDecimal v) {
        if (v == null) return BigDecimal.ZERO;
        BigDecimal r = v.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros();
        return r.scale() < 0 ? r.setScale(0) : r;
    }

    /**
     * Phase #12 — Đơn giá (chưa thuế) gửi Viettel: suy lại từ thành tiền / SL (đã
     * chuẩn 2 số lẻ), làm tròn 2 số lẻ. Nhờ vậy đơn giá × SL ≈ thành tiền mà vẫn
     * đúng format ≤2 số lẻ (vd dòng catcher qty>1 không còn 3-4 số lẻ).
     */
    private BigDecimal unitPriceForViettel(CalcedLine c) {
        BigDecimal q = to2Decimals(c.quantity() != null ? c.quantity() : BigDecimal.ONE);
        if (q.signum() <= 0) return to2Decimals(c.unitPriceNoTax());
        return to2Decimals(c.amountNoTax().divide(q, 2, RoundingMode.HALF_UP));
    }

    /**
     * 2026-12-30 (Phase #6) — Chiết khấu hiển thị thành 1 DÒNG RIÊNG trên HĐ.
     *
     * Định nghĩa MỚI (chống lệch + số lẻ):
     *   billDiscount = Σ(tiền hàng gồm thuế của các dòng) − finalAmount
     * Nhờ vậy:  Σ dòng − billDiscount = finalAmount  (SỐ KHÁCH ĐÃ TRẢ) tuyệt
     * đối, nguyên đồng. KHÔNG dùng discountAmount gốc (gây số lẻ như 47.688,9
     * và tổng lệch 840.313 thay vì 841.000).
     *
     * Đơn APP giữ logic cũ (discount rời), vì HĐ app dùng giá gross trước phí sàn.
     */
    private BigDecimal extractBillDiscount(PosOrder order) {
        boolean isApp = order.getOrderSource() != null && order.getOrderSource().isApp();
        if (isApp) {
            BigDecimal discount = order.getDiscountAmount() != null
                    ? order.getDiscountAmount() : BigDecimal.ZERO;
            return discount.subtract(computeItemLevelDiscount(order)).max(BigDecimal.ZERO);
        }
        BigDecimal finalAmt = order.getFinalAmount() != null
                ? order.getFinalAmount() : BigDecimal.ZERO;
        BigDecimal grossSum = BigDecimal.ZERO;
        for (CalcedLine c : buildNonDiscountedLines(order, true)) {
            grossSum = grossSum.add(c.amountWithTax());
        }
        return grossSum.subtract(finalAmt).max(BigDecimal.ZERO)
                .setScale(0, RoundingMode.HALF_UP);
    }

    /**
     * 2026-12-29 — HĐ xuất từ ĐƠN ĐỒNG BỘ (bản copy) muốn hiển thị chiết khấu
     * tổng bill thành 1 DÒNG RIÊNG trên HĐ, không phân bổ vào từng món. Dấu
     * hiệu: order.isCopied() = true (bản copy do PosOrderCopyService sinh ra).
     */
    private boolean shouldShowDiscountAsSeparateLine(PosOrder order) {
        // Phase #9 — CHỈ hiện dòng "Chiết khấu hóa đơn" khi có CHIẾT KHẤU THẬT
        // (voucher/manual/khách), KHÔNG hiện cho phần dư làm tròn (vd 888.001 vs
        // 888.000 → dư 1đ). Phần dư đó đã được enforceExactLines ép vào đơn giá
        // 1 món catcher nên tổng vẫn đúng mà không đẻ ra dòng chiết khấu sai.
        return Boolean.TRUE.equals(order.getIsCopied())
                && realBillDiscount(order).signum() > 0;
    }

    /**
     * Phase #9 — Chiết khấu bill THẬT: phần khách thực sự được giảm ở cấp bill
     * (voucher / giảm tay / eVoucher), = discountAmount − chiết khấu cấp item
     * (đã bake vào finalUnitPrice). KHÁC với phần dư làm tròn (grossSum −
     * finalAmount trong extractBillDiscount). Chỉ số này > 0 mới render dòng CK.
     */
    private BigDecimal realBillDiscount(PosOrder order) {
        BigDecimal discount = order.getDiscountAmount() != null
                ? order.getDiscountAmount() : BigDecimal.ZERO;
        return discount.subtract(computeItemLevelDiscount(order))
                .max(BigDecimal.ZERO)
                .setScale(0, RoundingMode.HALF_UP);
    }

    /**
     * Dựng dòng hóa đơn có PHÂN BỔ chiết khấu rời vào từng dòng theo tỷ lệ (gồm thuế),
     * để VAT tính trên số SAU giảm (chiết khấu thương mại giảm cơ sở tính thuế) —
     * thay cho việc để 1 dòng "Chiết khấu" riêng không chịu thuế.
     * Tổng (gồm thuế) các dòng được ép đúng = order.finalAmount.
     */
    private List<CalcedLine> buildDiscountedLines(PosOrder order, boolean includeVariantNote) {
        // 2026-12-29 — Khi hiển thị CK tổng thành 1 dòng riêng (đơn copy từ
        // sync), bypass phân bổ: trả về từng dòng với amount gross NGUYÊN,
        // VAT tính đầy đủ trên gross — HĐ sẽ thêm dòng selection=3 ở dưới.
        if (shouldShowDiscountAsSeparateLine(order)) {
            return buildNonDiscountedLines(order, includeVariantNote);
        }
        List<InvLine> lines = buildInvoiceLines(order, includeVariantNote);
        final int n = lines.size();

        // Gross (gồm thuế) từng dòng + tổng
        List<BigDecimal> gross = new ArrayList<>(n);
        BigDecimal totalGross = BigDecimal.ZERO;
        for (InvLine l : lines) {
            BigDecimal g = calcLineAmounts(l.priceWithTax(), l.quantity(), l.taxPct()).amountWithTax();
            gross.add(g);
            totalGross = totalGross.add(g);
        }

        // Chiết khấu rời (voucher/manual/customer) — phần chưa bake vào finalUnitPrice.
        BigDecimal remainingDiscount = (order.getDiscountAmount() != null
                ? order.getDiscountAmount() : BigDecimal.ZERO)
                .subtract(computeItemLevelDiscount(order))
                .max(BigDecimal.ZERO);

        // ── Đơn app: giá dòng đã là GROSS (trước phí sàn), không ép về finalAmount ──
        boolean isApp = order.getOrderSource() != null && order.getOrderSource().isApp();

        List<BigDecimal> netWithTax = new ArrayList<>(n);
        boolean applyDiscount = remainingDiscount.signum() > 0
                && totalGross.signum() > 0
                && remainingDiscount.compareTo(totalGross) < 0;
        if (applyDiscount) {
            for (int i = 0; i < n; i++) {
                BigDecimal disc = remainingDiscount.multiply(gross.get(i))
                        .divide(totalGross, 0, RoundingMode.HALF_UP);
                netWithTax.add(gross.get(i).subtract(disc));
            }
            // Ép tổng (gồm thuế): đơn app dùng tổng tự nhiên (gross, trước phí sàn);
            // đơn offline ép = finalAmount.
            BigDecimal sumNet = netWithTax.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal target = isApp ? sumNet
                    : (order.getFinalAmount() != null ? order.getFinalAmount() : sumNet);
            BigDecimal diff = target.subtract(sumNet);
            if (diff.signum() != 0 && n > 0) {
                int idx = 0;
                for (int i = 1; i < n; i++) if (gross.get(i).compareTo(gross.get(idx)) > 0) idx = i;
                netWithTax.set(idx, netWithTax.get(idx).add(diff));
            }
        } else {
            netWithTax.addAll(gross);   // không có chiết khấu rời → giữ nguyên
        }

        // Tính lại noTax/tax từ net (gồm thuế) theo thuế suất từng dòng.
        List<CalcedLine> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            InvLine l = lines.get(i);
            BigDecimal wt = netWithTax.get(i);
            int pct = l.taxPct();
            BigDecimal noTax;
            BigDecimal tax;
            if (pct > 0) {
                noTax = wt.multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(100 + pct), 0, RoundingMode.HALF_UP);
                tax = wt.subtract(noTax);
            } else {
                noTax = wt;
                tax = BigDecimal.ZERO;
            }
            BigDecimal q = l.quantity() != null ? l.quantity() : BigDecimal.ONE;
            BigDecimal unit = q.compareTo(BigDecimal.ZERO) > 0
                    ? noTax.divide(q, 0, RoundingMode.HALF_UP) : noTax;
            // Phase #36 — carry unitName từ InvLine sang CalcedLine
            out.add(new CalcedLine(l.name(), l.code(), q, pct, unit, noTax, wt, tax, l.unitName()));
        }

        // 2026-12-30 (ý #1) — CHỐNG LỆCH: ép mọi dòng unit×qty = thành tiền.
        // Đơn offline (không phải app, không tách CK riêng) ép Σ gồm thuế =
        // finalAmount; đơn app để tổng = Σ tự nhiên (giá gross trước phí sàn).
        boolean isAppOrder = order.getOrderSource() != null && order.getOrderSource().isApp();
        BigDecimal target = isAppOrder ? null : order.getFinalAmount();
        return enforceExactLines(out, target);
    }

    private List<ItemInfo> buildItemInfoList(PosOrder order) {
        return buildItemInfoList(order, true);
    }

    private List<ItemInfo> buildItemInfoList(PosOrder order, boolean includeVariantNote) {
        List<ItemInfo> items = new ArrayList<>();
        int line = 1;

        // Chiết khấu rời đã được PHÂN BỔ vào từng dòng (VAT trên net) → không còn dòng "Chiết khấu".
        for (CalcedLine c : buildDiscountedLines(order, includeVariantNote)) {
            items.add(ItemInfo.builder()
                    .lineNumber(line++)
                    .selection(1)
                    .itemCode(c.code() != null ? c.code() : "")
                    .itemName(c.name())
                    // Phase #36 — unitName theo InvLine (loose sale → "Kg"/"Lít",
                    // non-loose → "Phần"). Default "Phần" nếu thiếu.
                    .unitName(c.unitName() != null && !c.unitName().isBlank()
                            ? c.unitName() : "Phần")
                    // Phase #12 — SL & đơn giá ≤2 số lẻ (Viettel chỉ nhận 2 số lẻ).
                    .quantity(to2Decimals(c.quantity() != null ? c.quantity() : BigDecimal.ONE))
                    .unitPrice(unitPriceForViettel(c))
                    .itemTotalAmountWithoutTax(c.amountNoTax())
                    .itemTotalAmountAfterDiscount(c.amountNoTax())
                    .itemTotalAmountWithTax(c.amountWithTax())
                    .taxPercentage(c.taxPct() <= 0 ? -2 : c.taxPct())
                    .taxAmount(c.taxAmount())
                    .isIncreaseItem(null)
                    .build());
        }

        // 2026-12-29 — Thêm 1 dòng CHIẾT KHẤU HÓA ĐƠN (selection=3) khi đơn
        // xuất từ bản sync và còn chiết khấu tổng bill. Viettel render dòng
        // này RIÊNG ở cuối bảng, không cộng vào tiền hàng; ta tự trừ ra khỏi
        // tổng ở buildSummarizeInfo bên dưới.
        if (shouldShowDiscountAsSeparateLine(order)) {
            BigDecimal billDiscount = extractBillDiscount(order);
            items.add(ItemInfo.builder()
                    .lineNumber(line)
                    .selection(3)
                    .itemName("Chiết khấu hóa đơn")
                    .unitName("")
                    .itemTotalAmountWithoutTax(billDiscount)
                    .itemTotalAmountAfterDiscount(billDiscount)
                    .itemTotalAmountWithTax(billDiscount)
                    .taxPercentage(-2)
                    .taxAmount(BigDecimal.ZERO)
                    .itemDiscount(billDiscount)
                    .isIncreaseItem(Boolean.FALSE)
                    .build());
        }

        return items;
    }

    /**
     * 2026-12-29 — Dựng các dòng hóa đơn GIỮ GỐC gross, không phân bổ CK tổng.
     * VAT = VAT trên full gross (cho chuẩn với eHĐ VN khi CK đi dòng riêng).
     */
    private List<CalcedLine> buildNonDiscountedLines(PosOrder order, boolean includeVariantNote) {
        List<InvLine> lines = buildInvoiceLines(order, includeVariantNote);
        List<CalcedLine> out = new ArrayList<>(lines.size());
        for (InvLine l : lines) {
            LineAmounts a = calcLineAmounts(l.priceWithTax(), l.quantity(), l.taxPct());
            BigDecimal q = l.quantity() != null ? l.quantity() : BigDecimal.ONE;
            BigDecimal unitNoTax = q.compareTo(BigDecimal.ZERO) > 0
                    ? a.amountNoTax().divide(q, 0, RoundingMode.HALF_UP) : a.amountNoTax();
            out.add(new CalcedLine(l.name(), l.code(), q, l.taxPct(),
                    unitNoTax, a.amountNoTax(), a.amountWithTax(), a.taxAmount(),
                    l.unitName()));
        }
        // 2026-12-30 (ý #1) — ép identity unit×qty cho từng dòng. Không ép tổng
        // (đã có dòng chiết khấu riêng selection=3 lo phần tổng).
        return enforceExactLines(out, null);
    }

    /**
     * Tổng hợp tiền — nhận includeVariantNote để LUÔN khớp với buildItemInfoList
     * (tên dòng không ảnh hưởng số tiền, nhưng giữ nhất quán nếu sau này
     * buildInvoiceLines thay đổi logic theo cờ này).
     */
    private SummarizeInfo buildSummarizeInfo(PosOrder order, boolean includeVariantNote) {
        // Chiết khấu đã phân bổ vào từng dòng → tổng tính thẳng trên net, không trừ CK rời nữa.
        BigDecimal totalNoTax = BigDecimal.ZERO;
        BigDecimal totalVat   = BigDecimal.ZERO;

        for (CalcedLine c : buildDiscountedLines(order, includeVariantNote)) {
            totalNoTax = totalNoTax.add(c.amountNoTax());
            totalVat   = totalVat.add(c.taxAmount());
        }

        // 2026-12-29 — Nếu CK tổng được hiển thị dòng riêng: trừ discount khỏi
        // totalAmountAfterDiscount + totalAmountWithTax, set discountAmount
        // trong summary. VAT vẫn tính trên gross.
        boolean separateDiscount = shouldShowDiscountAsSeparateLine(order);
        BigDecimal billDiscount  = separateDiscount ? extractBillDiscount(order) : BigDecimal.ZERO;

        // 2026-12-30 (ý #1) — TỔNG = Σ các dòng ĐÃ CHUẨN HOÁ (nguồn sự thật duy
        // nhất), KHÔNG lấy thẳng order.finalAmount nữa → summary không bao giờ
        // lệch với các dòng. enforceExactLines đã ép Σ ≈ finalAmount cho đơn
        // offline, nên tổng vẫn khớp số khách trả mà vẫn nhất quán nội bộ.
        BigDecimal invoiceTotal;
        if (separateDiscount) {
            invoiceTotal = totalNoTax.add(totalVat).subtract(billDiscount).max(BigDecimal.ZERO);
        } else {
            invoiceTotal = totalNoTax.add(totalVat);
        }

        BigDecimal afterDiscountNoTax = separateDiscount
                ? totalNoTax.subtract(billDiscount).max(BigDecimal.ZERO)
                : totalNoTax;

        return SummarizeInfo.builder()
                .sumOfTotalLineAmountWithoutTax(totalNoTax)
                .totalAmountAfterDiscount(afterDiscountNoTax)
                .totalAmountWithoutTax(afterDiscountNoTax)
                .totalTaxAmount(totalVat)
                .totalAmountWithTax(invoiceTotal)
                .totalAmountWithTaxInWords(NumberToWordsVN.convert(invoiceTotal.longValue()))
                .discountAmount(separateDiscount ? billDiscount : null)
                .build();
    }

    /**
     * Tổng hợp thuế theo thuế suất — nhận includeVariantNote để LUÔN khớp với
     * buildItemInfoList / buildSummarizeInfo.
     */
    private List<TaxBreakdown> buildTaxBreakdowns(PosOrder order, boolean includeVariantNote) {
        Map<Integer, BigDecimal[]> groups = new LinkedHashMap<>();

        for (CalcedLine c : buildDiscountedLines(order, includeVariantNote)) {
            int viettelPct = c.taxPct() <= 0 ? -2 : c.taxPct();
            groups.merge(viettelPct, new BigDecimal[]{c.amountNoTax(), c.taxAmount()},
                    (x, y) -> new BigDecimal[]{x[0].add(y[0]), x[1].add(y[1])});
        }

        List<TaxBreakdown> result = new ArrayList<>();
        groups.forEach((pct, v) -> result.add(TaxBreakdown.builder()
                .taxPercentage(pct).taxableAmount(v[0]).taxAmount(v[1]).build()));
        return result;
    }

    // ════════════════════════════════════════════════════════════════
    // HÓA ĐƠN TẶNG (gift invoice) — cho các item giảm 100% về 0
    // ════════════════════════════════════════════════════════════════

    /** Kiểm tra đơn có item giảm về 0 không (hóa đơn tặng có cần phát hành không). */
    public static boolean hasGiftItems(PosOrder order) {
        if (order.getItems() == null) return false;
        for (PosOrderItem poi : order.getItems()) {
            BigDecimal fin = poi.getFinalUnitPrice();
            if (fin == null || fin.compareTo(BigDecimal.ZERO) <= 0) return true;
        }
        return false;
    }

    /** Các item giá cuối = 0 — nguồn hàng cho hóa đơn tặng. */
    private List<InvLine> buildGiftInvoiceLines(PosOrder order) {
        boolean takeAway = order.getOrderSource() == OrderSource.TAKE_AWAY;
        List<InvLine> lines = new ArrayList<>();
        if (order.getItems() == null) return lines;

        for (PosOrderItem poi : order.getItems()) {
            BigDecimal fin = poi.getFinalUnitPrice();
            if (fin != null && fin.compareTo(BigDecimal.ZERO) > 0) continue;   // không phải gift

            int taxPct = poi.getVatPercent() != null
                    ? poi.getVatPercent() : config.getDefaultTaxPercent();

            // Giá hiển thị trên hóa đơn tặng = giá niêm yết GỐC (trước giảm)
            BigDecimal defaultPrice = poi.getDefaultPrice() != null
                    ? poi.getDefaultPrice() : BigDecimal.ZERO;
            if (defaultPrice.compareTo(BigDecimal.ZERO) <= 0) continue;        // không có giá gốc → bỏ qua

            lines.add(new InvLine(
                    itemDisplayName(poi, true, takeAway),
                    BigDecimal.valueOf(poi.getQuantity()),
                    defaultPrice,
                    taxPct,
                    skuOf(poi.getProductId())));
        }
        return lines;
    }

    private List<ItemInfo> buildGiftItemInfoList(PosOrder order, String mainInvoiceRef) {
        List<ItemInfo> items = new ArrayList<>();
        int line = 1;
        for (InvLine l : buildGiftInvoiceLines(order)) {
            LineAmounts a = calcLineAmounts(l.priceWithTax(), l.quantity(), l.taxPct());

            // 2026-12-30 (ý #1) — ép identity unit×qty cho cả HĐ tặng.
            CalcedLine gc = recomputeFromUnitNoTax(new CalcedLine(
                    l.name(), l.code(),
                    l.quantity() != null ? l.quantity() : BigDecimal.ONE, l.taxPct(),
                    a.unitPriceNoTax(), a.amountNoTax(), a.amountWithTax(), a.taxAmount(),
                    l.unitName()), a.unitPriceNoTax());

            items.add(ItemInfo.builder()
                    .lineNumber(line++)
                    .selection(1)
                    .itemCode(l.code() != null ? l.code() : "")
                    .itemName(l.name())
                    // Phase #36 — unitName theo InvLine (gift luôn "Phần" vì
                    // là món tặng cấp order, không bán theo định lượng).
                    .unitName(l.unitName() != null && !l.unitName().isBlank()
                            ? l.unitName() : "Phần")
                    // Phase #12 — SL & đơn giá ≤2 số lẻ (Viettel chỉ nhận 2 số lẻ).
                    .quantity(to2Decimals(gc.quantity() != null ? gc.quantity() : BigDecimal.ONE))
                    .unitPrice(unitPriceForViettel(gc))
                    .itemTotalAmountWithoutTax(gc.amountNoTax())
                    .itemTotalAmountAfterDiscount(gc.amountNoTax())
                    .itemTotalAmountWithTax(gc.amountWithTax())
                    .taxPercentage(l.taxPct() <= 0 ? -2 : l.taxPct())
                    .taxAmount(gc.taxAmount())
                    .isIncreaseItem(null)
                    .build());
        }

        // Dòng ghi chú (selection=2 = ghi chú trong bảng, không có số/giá)
        String noteText = mainInvoiceRef != null && !mainInvoiceRef.isBlank()
                ? "Hàng tặng kèm hóa đơn " + mainInvoiceRef + ", không thu"
                : "Hàng tặng kèm, không thu";
        items.add(ItemInfo.builder()
                .lineNumber(line)
                .selection(2)
                .itemName(noteText)
                .taxPercentage(-2)
                .isIncreaseItem(null)
                .build());

        return items;
    }

    private SummarizeInfo buildGiftSummarizeInfo(PosOrder order) {
        BigDecimal totalNoTax = BigDecimal.ZERO;
        BigDecimal totalVat   = BigDecimal.ZERO;
        for (InvLine l : buildGiftInvoiceLines(order)) {
            // 2026-12-30 (ý #1) — khớp identity với buildGiftItemInfoList.
            LineAmounts a = calcLineAmounts(l.priceWithTax(), l.quantity(), l.taxPct());
            CalcedLine gc = recomputeFromUnitNoTax(new CalcedLine(l.name(), l.code(),
                    l.quantity() != null ? l.quantity() : BigDecimal.ONE, l.taxPct(),
                    a.unitPriceNoTax(), a.amountNoTax(), a.amountWithTax(), a.taxAmount(),
                    l.unitName()), a.unitPriceNoTax());
            totalNoTax = totalNoTax.add(gc.amountNoTax());
            totalVat   = totalVat.add(gc.taxAmount());
        }
        BigDecimal totalWithTax = totalNoTax.add(totalVat);
        return SummarizeInfo.builder()
                .sumOfTotalLineAmountWithoutTax(totalNoTax)
                .totalAmountAfterDiscount(totalNoTax)
                .totalAmountWithoutTax(totalNoTax)
                .totalTaxAmount(totalVat)
                .totalAmountWithTax(totalWithTax)
                .totalAmountWithTaxInWords(NumberToWordsVN.convert(totalWithTax.longValue()))
                .discountAmount(null)
                .build();
    }

    private List<TaxBreakdown> buildGiftTaxBreakdowns(PosOrder order) {
        Map<Integer, BigDecimal[]> groups = new LinkedHashMap<>();
        for (InvLine l : buildGiftInvoiceLines(order)) {
            int viettelPct = l.taxPct() <= 0 ? -2 : l.taxPct();
            LineAmounts a  = calcLineAmounts(l.priceWithTax(), l.quantity(), l.taxPct());
            CalcedLine gc = recomputeFromUnitNoTax(new CalcedLine(l.name(), l.code(),
                    l.quantity() != null ? l.quantity() : BigDecimal.ONE, l.taxPct(),
                    a.unitPriceNoTax(), a.amountNoTax(), a.amountWithTax(), a.taxAmount(),
                    l.unitName()), a.unitPriceNoTax());
            groups.merge(viettelPct, new BigDecimal[]{gc.amountNoTax(), gc.taxAmount()},
                    (x, y) -> new BigDecimal[]{x[0].add(y[0]), x[1].add(y[1])});
        }
        List<TaxBreakdown> result = new ArrayList<>();
        groups.forEach((pct, v) -> result.add(TaxBreakdown.builder()
                .taxPercentage(pct).taxableAmount(v[0]).taxAmount(v[1]).build()));
        return result;
    }

    /**
     * Build request hóa đơn tặng — dùng cho preview và phát hành.
     *
     * @param mainInvoiceRef mã hóa đơn chính để chèn vào ghi chú
     *                       ("Hàng tặng kèm hóa đơn <mã>, không thu").
     *                       null khi preview trước khi phát hành hóa đơn chính.
     */
    public CreateInvoiceRequest buildGiftInvoiceRequest(PosOrder order,
                                                        BuyerInfo buyer,
                                                        String mainInvoiceRef) {
        return buildGiftInvoiceRequest(order, buyer, mainInvoiceRef, null);
    }

    /**
     * 2026-11-28: bản có `store`. Trước đây hóa đơn TẶNG luôn lấy ký hiệu từ
     * application.yml (C26MOT) dù hóa đơn chính đã phát hành bằng C26MOA/C26MOB
     * → hai hóa đơn của cùng một đơn nằm ở hai dải khác nhau.
     */
    public CreateInvoiceRequest buildGiftInvoiceRequest(PosOrder order,
                                                        BuyerInfo buyer,
                                                        String mainInvoiceRef,
                                                        EInvoiceStore store) {
        String templateCode  = store != null ? store.getTemplateCode()  : config.templateCodeFor(true);
        String invoiceSeries = store != null ? store.getInvoiceSeries() : config.invoiceSeriesFor(true);
        if (store == null) {
            log.warn("[EInvoice][Gift] Đơn {} phát hành HĐ tặng KHÔNG kèm cửa hàng "
                            + "→ dùng ký hiệu mặc định {}/{}.",
                    order.getOrderCode(), templateCode, invoiceSeries);
        }

        GeneralInvoiceInfo generalInfo = GeneralInvoiceInfo.builder()
                .invoiceType(config.invoiceTypeFor(true))      // POS template
                .templateCode(templateCode)
                .invoiceSeries(invoiceSeries)
                .currencyCode("VND")
                .exchangeRate(1)
                .adjustmentType("1")
                .paymentStatus(true)
                .cusGetInvoiceRight(true)
                .invoiceIssuedDate(resolveIssuedDate(order, invoiceSeries))
                .transactionUuid(null)
                .build();

        List<PaymentMethod> payments = List.of(
                PaymentMethod.builder()
                        .paymentMethod(mapPaymentMethodCode(order.getPaymentMethod()))
                        .paymentMethodName(mapPaymentMethod(order.getPaymentMethod()))
                        .build());

        return CreateInvoiceRequest.builder()
                .generalInvoiceInfo(generalInfo)
                .sellerInfo(buildSellerInfo(store))
                .buyerInfo(buyer)
                .payments(payments)
                .itemInfo(buildGiftItemInfoList(order, mainInvoiceRef))
                .taxBreakdowns(buildGiftTaxBreakdowns(order))
                .summarizeInfo(buildGiftSummarizeInfo(order))
                .metadata(List.of(Metadata.builder()
                        .keyTag("invoiceNote")
                        .stringValue("Hóa đơn hàng tặng" + (mainInvoiceRef != null
                                ? " cho hóa đơn " + mainInvoiceRef : ""))
                        .valueType("text")
                        .keyLabel("Ghi chú")
                        .build()))
                .build();
    }

    /** Xem trước PDF hóa đơn tặng (không ký, không lưu). */
    public String previewGiftInvoice(PosOrder order, BuyerInfo buyer, String mainInvoiceRef) {
        return previewGiftInvoice(order, buyer, mainInvoiceRef, null);
    }

    /** Xem trước PDF hóa đơn tặng theo ĐÚNG ký hiệu của cửa hàng đã chọn. */
    public String previewGiftInvoice(PosOrder order, BuyerInfo buyer,
                                     String mainInvoiceRef, EInvoiceStore store) {
        return previewPreparedInvoice(buildGiftInvoiceRequest(order, buyer, mainInvoiceRef, store));
    }

    /** Phát hành hóa đơn tặng — ký + gửi Viettel. */
    public EInvoiceResult issueGiftInvoice(PosOrder order, BuyerInfo buyer, String mainInvoiceRef) {
        return issueGiftInvoice(order, buyer, mainInvoiceRef, null);
    }

    /** Phát hành hóa đơn tặng theo ĐÚNG ký hiệu của cửa hàng đã chọn. */
    public EInvoiceResult issueGiftInvoice(PosOrder order, BuyerInfo buyer,
                                           String mainInvoiceRef, EInvoiceStore store) {
        return issuePreparedInvoice(buildGiftInvoiceRequest(order, buyer, mainInvoiceRef, store));
    }

    // ════════════════════════════════════════════════════════════════
    // PRIVATE — HTTP call
    // ════════════════════════════════════════════════════════════════

    /**
     * Luồng USB token 3 bước:
     *   B1. createInvoiceUsbTokenGetHash    → nhận hashData + reservationCode
     *   B2. Ký hashData bằng USB token      → signatureBase64
     *   B3. createInvoiceUsbTokenInsertSignature → nhận invoiceNo
     */
    private EInvoiceResult issueInvoiceUsbToken(CreateInvoiceRequest req) {
        log.info("[EInvoice][USB] Bắt đầu luồng USB token");
        try {
            // ── Bước 0: Pre-check USB token ─────────────────────
            // Nếu token chưa cắm / driver sai / PIN sai, fail NGAY — không gọi
            // B1 GetHash để tránh để lại phiên ký treo bên Viettel (sẽ chặn
            // mọi phát hành kế tiếp với lỗi "Tồn tại hóa đơn đang xử lý").
            try {
                usbTokenSigner.verifyAccessible();
            } catch (Exception e) {
                log.warn("[EInvoice][USB] Pre-check thất bại — bỏ qua B1 GetHash: {}", e.getMessage());
                return errorResult(e.getMessage());
            }

            // ── Bước 1: GetHash ──────────────────────────────────
            String certSerial = config.getCertificateSerial() != null
                    ? config.getCertificateSerial()
                    : usbTokenSigner.getCertificateSerial();

            // Gắn certificateSerial + validation vào generalInvoiceInfo
            req.getGeneralInvoiceInfo().setCertificateSerial(certSerial);
            req.getGeneralInvoiceInfo().setValidation(0);

            // transactionUuid đã được sinh ở buildInvoiceRequest; chỉ dùng lại.
            String txUuid = req.getGeneralInvoiceInfo().getTransactionUuid();
            log.info("[EInvoice][USB] transactionUuid={}", txUuid);

            String getHashUrl = config.getBaseUrl()
                    + "/InvoiceAPI/InvoiceWS/createInvoiceUsbTokenGetHash/"
                    + config.getSupplierTaxCode();

            log.info("[EInvoice][USB] B1 GetHash url={}", getHashUrl);
            try { log.info("[EInvoice][USB] B1 REQUEST: {}", objectMapper.writeValueAsString(req)); }
            catch (Exception ignore) {}

            ResponseEntity<String> hashResp = restTemplate.exchange(
                    getHashUrl, HttpMethod.POST,
                    new HttpEntity<>(req, buildHeaders()), String.class);
            log.info("[EInvoice][USB] B1 RESPONSE: {}", hashResp.getBody());

            ViettelInvoiceDto.GetHashResponse hashBody =
                    objectMapper.readValue(hashResp.getBody(), ViettelInvoiceDto.GetHashResponse.class);

            if (!hashBody.isSuccess()) {
                var ex = ViettelErrorTranslator.translate(
                        hashResp.getBody(), req.getGeneralInvoiceInfo(), 200, objectMapper);
                log.warn("[EInvoice][USB] GetHash bị từ chối ({}): {} | raw={}",
                        ex.getKind(), ex.getMessage(), ex.getRawDetail());
                return errorResult(ex.getMessage());
            }
            if (hashBody.getResult() == null || hashBody.getResult().getHashData() == null) {
                return errorResult("[GetHash] Không nhận được hashData từ Viettel");
            }

            String hashData        = hashBody.getResult().getHashData();
            String reservationCode = hashBody.getResult().getReservationCode();
            // Một số build Viettel (prod HKD) không trả reservationCode trong result;
            // dùng lại chính transactionUuid vừa sinh ra — Viettel pin chung session đó.
            if (reservationCode == null || reservationCode.isBlank()) {
                reservationCode = txUuid;
                log.info("[EInvoice][USB] B1 reservationCode không có trong response, fallback = transactionUuid");
            }
            log.info("[EInvoice][USB] B1 OK hashData={} reservationCode={}", hashData, reservationCode);

            // ── Bước 2: Ký bằng USB token ────────────────────────
            log.info("[EInvoice][USB] B2 Ký bằng USB token...");
            String signature = usbTokenSigner.sign(hashData);
            log.info("[EInvoice][USB] B2 Ký xong, signature length={}", signature.length());

            // ── Bước 3: InsertSignature ──────────────────────────
            // Body B3 KHÔNG phải whole CreateInvoiceRequest (sai so với docs).
            // Viettel DTO AfterSignInvoiceUSB chỉ nhận 4 field flat:
            //   supplierTaxCode, templateCode, hashString, signature (lưu ý:
            //   field name là "signature" — không phải "signatureValue").
            // Payload sai cũ bị từ chối bằng HAS_STRING_REQUIRED / SIGNATURE_VALUE_REQUIRED.
            Map<String, Object> insertBody = new LinkedHashMap<>();
            insertBody.put("supplierTaxCode", config.getSupplierTaxCode());
            insertBody.put("templateCode",    req.getGeneralInvoiceInfo().getTemplateCode());
            insertBody.put("hashString",      hashData);
            insertBody.put("signature",       signature);

            String insertUrl = config.getBaseUrl()
                    + "/InvoiceAPI/InvoiceWS/createInvoiceUsbTokenInsertSignature";
            log.info("[EInvoice][USB] B3 InsertSignature url={}", insertUrl);
            try { log.info("[EInvoice][USB] B3 REQUEST: {}", objectMapper.writeValueAsString(insertBody)); }
            catch (Exception ignore) {}

            ResponseEntity<String> insertResp = restTemplate.exchange(
                    insertUrl, HttpMethod.POST,
                    new HttpEntity<>(insertBody, buildHeaders()), String.class);
            log.info("[EInvoice][USB] B3 RESPONSE: {}", insertResp.getBody());

            ViettelInvoiceDto.CreateInvoiceResponse insertBodyParsed =
                    objectMapper.readValue(insertResp.getBody(), ViettelInvoiceDto.CreateInvoiceResponse.class);

            String errCode = insertBodyParsed.getErrorCode();
            boolean ok = errCode == null || errCode.isBlank() || "200".equals(errCode);
            if (!ok) {
                var ex = ViettelErrorTranslator.translate(
                        insertResp.getBody(), req.getGeneralInvoiceInfo(), 200, objectMapper);
                log.warn("[EInvoice][USB] InsertSignature bị từ chối ({}): {} | raw={}",
                        ex.getKind(), ex.getMessage(), ex.getRawDetail());
                return errorResult(ex.getMessage());
            }

            ViettelInvoiceDto.CreateInvoiceResponse.InvoiceResult vr = insertBodyParsed.getResult();
            String invoiceNo       = vr != null ? vr.getInvoiceNo()       : insertBodyParsed.getInvoiceNo();
            String resCode         = vr != null ? vr.getReservationCode() : null;
            // CHÚ Ý: vr.getTransactionID() là HASH nội bộ Viettel trả về
            // (vd "FrmDZzakRGIyDWgKJHY/nAt6qx4="), KHÔNG dùng để sendToCqt.
            // Viettel tìm hóa đơn theo transactionUuid gốc (UUID ta sinh ở B0).
            // Lưu lại txUuid để sendToCqt sau này tìm đúng.

            log.info("[EInvoice][USB] Hoàn tất invoiceNo={}", invoiceNo);
            EInvoiceResult r = new EInvoiceResult();
            r.setInvoiceNo(invoiceNo);
            r.setReservationCode(resCode);
            r.setTransactionID(txUuid);   // UUID gốc, để sendToCqt dùng sau
            // Luồng USB trước đây KHÔNG set invoiceIssuedDate → PosOrder.eInvoiceIssuedDate
            // luôn null, nên không có mốc nào để kiểm tra thứ tự thời gian của dải.
            Long issuedAt = req.getGeneralInvoiceInfo().getInvoiceIssuedDate();
            r.setInvoiceIssuedDate(issuedAt != null ? issuedAt : System.currentTimeMillis());
            r.setTemplateCode(req.getGeneralInvoiceInfo().getTemplateCode());
            r.setInvoiceSeries(req.getGeneralInvoiceInfo().getInvoiceSeries());
            r.setStatus("ISSUED");
            return r;

        } catch (org.springframework.web.client.HttpStatusCodeException e) {
            var ex = ViettelErrorTranslator.translate(
                    e.getResponseBodyAsString(), req.getGeneralInvoiceInfo(),
                    e.getStatusCode().value(), objectMapper);
            log.warn("[EInvoice][USB] Viettel từ chối ({}): {} | raw={}",
                    ex.getKind(), ex.getMessage(), ex.getRawDetail());
            return errorResult(ex.getMessage());
        } catch (org.springframework.web.client.ResourceAccessException e) {
            var ex = ViettelErrorTranslator.unreachable(e);
            log.warn("[EInvoice][USB] {}", ex.getMessage());
            return errorResult(ex.getMessage());
        } catch (Exception e) {
            log.error("[EInvoice][USB] Lỗi không xác định: {}", e.getMessage(), e);
            // Nếu exception đã có prefix "Lỗi ký USB token:" (từ UsbTokenSigner)
            // hoặc "USB token không sẵn sàng..." (từ verifyAccessible), trả thẳng,
            // tránh double prefix "Lỗi ký USB token: Lỗi ký USB token:".
            String msg = e.getMessage() != null ? e.getMessage() : "lỗi không xác định";
            if (msg.startsWith("Lỗi ký USB token:") || msg.startsWith("USB token")
                    || msg.startsWith("Lỗi USB token:") || msg.startsWith("PIN USB")
                    || msg.startsWith("Không load được") || msg.startsWith("Không tìm thấy PrivateKey")) {
                return errorResult(msg);
            }
            return errorResult("Lỗi ký USB token: " + msg);
        }
    }

    private EInvoiceResult issueInvoice(CreateInvoiceRequest req, boolean isDraft) {
        String endpoint = isDraft
                ? "/InvoiceAPI/InvoiceWS/createOrUpdateInvoiceDraft/"
                : "/InvoiceAPI/InvoiceWS/createInvoice/";
        String url = config.getBaseUrl() + endpoint + config.getSupplierTaxCode();
        log.info("[EInvoice] {} draft={}", endpoint, isDraft);

        log.info("Body: {}", req);
        try {
            // Log body thực tế để debug
            try { log.info("[EInvoice] REQUEST BODY: {}", objectMapper.writeValueAsString(req)); }
            catch (Exception ignore) {}

            // Lấy raw string trước để debug deserialization
            ResponseEntity<String> rawResp = restTemplate.exchange(
                    url, HttpMethod.POST,
                    new HttpEntity<>(req, buildHeaders()),
                    String.class);
            log.info("[EInvoice] RAW RESPONSE: {}", rawResp.getBody());

            CreateInvoiceResponse body = objectMapper.readValue(rawResp.getBody(), CreateInvoiceResponse.class);
            if (body == null) return errorResult("Viettel trả về response rỗng");

            // Viettel trả errorCode=null hoặc errorCode="" hoặc errorCode="200" khi thành công
            String errCode = body.getErrorCode();
            boolean ok = errCode == null || errCode.isBlank() || "200".equals(errCode);

            if (!ok) {
                var ex = ViettelErrorTranslator.translate(
                        rawResp.getBody(), req.getGeneralInvoiceInfo(), 200, objectMapper);
                log.warn("[EInvoice] Viettel từ chối ({}): {} | raw={}",
                        ex.getKind(), ex.getMessage(), ex.getRawDetail());
                return errorResult(ex.getMessage());
            }

            // invoiceNo / reservationCode nằm trong result nested
            CreateInvoiceResponse.InvoiceResult vr = body.getResult();
            String invoiceNo       = vr != null ? vr.getInvoiceNo()       : body.getInvoiceNo();
            String reservationCode = vr != null ? vr.getReservationCode() : null;
            // KHÔNG dùng vr.getTransactionID() (= hash nội bộ Viettel), dùng
            // transactionUuid ta đã sinh ở buildInvoiceRequest để sendToCqt sau này.
            String txUuid          = req.getGeneralInvoiceInfo().getTransactionUuid();

            log.info("[EInvoice] Thành công invoiceNo={} reservationCode={} txUuid={}",
                    invoiceNo, reservationCode, txUuid);

            EInvoiceResult r = new EInvoiceResult();
            r.setInvoiceNo(invoiceNo);
            r.setReservationCode(reservationCode);
            r.setTransactionID(txUuid);
            Long issuedAt = body.getInvoiceIssuedDate() != null
                    ? body.getInvoiceIssuedDate()
                    : req.getGeneralInvoiceInfo().getInvoiceIssuedDate();
            r.setInvoiceIssuedDate(issuedAt);
            r.setTemplateCode(req.getGeneralInvoiceInfo().getTemplateCode());
            r.setInvoiceSeries(req.getGeneralInvoiceInfo().getInvoiceSeries());
            r.setStatus(isDraft ? "DRAFT" : "ISSUED");
            return r;

        } catch (HttpClientErrorException e) {
            // ── SỬA 2026-11-28: bỏ nhánh retry 401 ──────────────────────
            // buildHeaders() dùng BASIC auth (username:password), KHÔNG phải
            // Bearer token → không có khái niệm "token hết hạn". 401 với Basic
            // nghĩa là sai username/password, retry vô ích. Chỉ dịch lỗi & trả về.
            var ex = ViettelErrorTranslator.translate(
                    e.getResponseBodyAsString(), req.getGeneralInvoiceInfo(),
                    e.getStatusCode().value(), objectMapper);
            log.warn("[EInvoice] Viettel từ chối ({}): {} | raw={}",
                    ex.getKind(), ex.getMessage(), ex.getRawDetail());
            return errorResult(ex.getMessage());
        } catch (org.springframework.web.client.ResourceAccessException e) {
            var ex = ViettelErrorTranslator.unreachable(e);
            log.warn("[EInvoice] {}", ex.getMessage());
            return errorResult(ex.getMessage());
        } catch (Exception e) {
            log.error("[EInvoice] Lỗi không xác định: {}", e.getMessage(), e);
            return errorResult(e.getMessage());
        }
    }

    // ════════════════════════════════════════════════════════════════
    // PRIVATE — Helpers
    // ════════════════════════════════════════════════════════════════

    private EInvoiceResult errorResult(String message) {
        EInvoiceResult r = new EInvoiceResult();
        r.setStatus("ERROR");
        r.setErrorMessage(message);
        return r;
    }

    private String mapPaymentMethod(String m) {
        if (m == null) return "TM";
        return switch (m.toUpperCase()) {
            case "CASH"                      -> "TM";
            case "BANK_TRANSFER","TRANSFER", "CARD", "MOMO","VNPAY","ZALOPAY"  -> "CK";
            default                          -> "TM/CK";
        };
    }

    private String mapPaymentMethodCode(String m) {
        if (m == null) return "1";
        return switch (m.toUpperCase()) {
            case "CASH"                                -> "1";
            case "BANK_TRANSFER","TRANSFER",
                 "MOMO","VNPAY","ZALOPAY","CARD"      -> "2";
            default                                    -> "1";  // fallback tiền mặt
        };
    }
}