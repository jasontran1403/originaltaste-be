package com.originaltaste.server.service;

import com.originaltaste.server.config.PosInvoiceCopyConfig;
import com.originaltaste.server.entity.User;
import com.originaltaste.server.entity.pos.*;
import com.originaltaste.server.enumtype.PosOrderStatus;
import com.originaltaste.server.repository.UserRepository;
import com.originaltaste.server.repository.pos.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Copy 1 đơn (đã lưu ở store gốc) sang tài khoản/store bắc cầu để xuất hóa đơn.
 *
 * Nguyên tắc:
 *  - KHÔNG trừ kho (không xử lý inventory).
 *  - KHÔNG tích lũy khách hàng.
 *  - KHÔNG tính doanh thu (đơn copy được flag isCopied = true, bị filter khỏi
 *    mọi query báo cáo / thống kê / kết ca).
 *  - Copy đầy đủ header + items + ingredients + einvoice fields để trang
 *    "Quản lý hóa đơn" ở tài khoản target hoạt động như đơn thường.
 *
 * Phase 6.2:
 *  - Thêm overload nhận bulkComboMode + comboModeOverrides để sync sheet
 *    có thể override cách hiển thị combo (MERGED / SPLIT) khi tạo bản copy.
 *
 * Phase #24:
 *  - Thêm overload 6-args nhận removedItemIds — Set id các item FE đã bỏ khỏi
 *    giỏ trong sheet sync. Các item này KHÔNG được copy sang đơn bản copy.
 *  - Nếu removedItemIds rỗng toàn bộ items của source → throw rõ ràng.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class PosOrderCopyService {

    private final PosInvoiceCopyConfig       cfg;
    private final PosOrderRepository         orderRepo;
    private final PosOrderItemRepository     itemRepo;
    private final PosOrderItemIngredientRepository itemIngRepo;
    private final PosStoreRepository         storeRepo;
    private final UserRepository             userRepo;
    private final PosAutoShiftService        autoShiftService;
    // 2026-12-30 (ý #3) — lấy thuế mặc định theo CONFIG món/combo khi snapshot
    // thiếu, thay cho hardcode 8%/defaultVatPercent.
    private final PosProductRepository       productRepo;
    private final PosIngredientRepository    ingredientRepo;

    /**
     * Phase #32 — VAT default đọc từ yml (einvoice.default-tax-percent).
     * Khi VAT giảm hết hạn (31/12/2027) → đổi yml sang 10 là xong, không cần
     * đụng code. Fallback mặc định = 10 nếu config thiếu.
     */
    @Value("${einvoice.default-tax-percent:10}")
    private int defaultVatPercent;

    // ═══════════════════════════════════════════════════════════════
    // Overloads (giữ signature cũ để không break caller khác).
    // ═══════════════════════════════════════════════════════════════

    @Transactional
    public PosOrder copyOrderForInvoice(PosOrder source) {
        return copyOrderForInvoice(source, Collections.emptyMap(), Collections.emptyMap(),
                null, Collections.emptyMap(), Collections.emptySet());
    }

    @Transactional
    public PosOrder copyOrderForInvoice(PosOrder source, Map<Long, BigDecimal> priceOverrides) {
        return copyOrderForInvoice(source, priceOverrides, Collections.emptyMap(),
                null, Collections.emptyMap(), Collections.emptySet());
    }

    @Transactional
    public PosOrder copyOrderForInvoice(PosOrder source, Map<Long, BigDecimal> priceOverrides,
                                        Map<Long, Integer> vatOverrides) {
        return copyOrderForInvoice(source, priceOverrides, vatOverrides,
                null, Collections.emptyMap(), Collections.emptySet());
    }

    /**
     * Phase 6.2 — Overload 5-args với combo split override (delegate về 6-args).
     *
     * @param bulkComboMode        "MERGED" | "SPLIT" | null — áp cho MỌI item combo trong đơn
     * @param comboModeOverrides   Map itemId → mode riêng (ưu tiên cao hơn bulkComboMode)
     */
    @Transactional
    public PosOrder copyOrderForInvoice(PosOrder source,
                                        Map<Long, BigDecimal> priceOverrides,
                                        Map<Long, Integer> vatOverrides,
                                        String bulkComboMode,
                                        Map<Long, String> comboModeOverrides) {
        return copyOrderForInvoice(source, priceOverrides, vatOverrides,
                bulkComboMode, comboModeOverrides, Collections.emptySet());
    }

    /**
     * Phase #24 — Overload 6-args với removedItemIds.
     *
     * @param removedItemIds   Set id các PosOrderItem đã bị user bỏ khỏi giỏ
     *                         trong sheet sync HĐ. Các item này sẽ không có
     *                         bản copy. Nếu Set rỗng → copy toàn bộ như cũ.
     *                         Nếu Set bằng với toàn bộ items của source → throw.
     *
     * Phase #35 — Delegate về overload 7-args với invoiceOverride=null.
     */
    @Transactional
    public PosOrder copyOrderForInvoice(PosOrder source,
                                        Map<Long, BigDecimal> priceOverrides,
                                        Map<Long, Integer> vatOverrides,
                                        String bulkComboMode,
                                        Map<Long, String> comboModeOverrides,
                                        Set<Long> removedItemIds) {
        return copyOrderForInvoice(source, priceOverrides, vatOverrides,
                bulkComboMode, comboModeOverrides, removedItemIds, null, false, null);
    }

    /**
     * Phase #35 — Overload 7-args với invoiceOverride.
     *
     * @param invoiceOverride Nếu non-null + enabled=true thì bản copy dùng 4
     *                        field của override thay cho source.invoice_*:
     *                          - buyerName       → copy.customerName
     *                            (ViettelEInvoiceService đọc customerName làm
     *                            "Tên khách hàng" trên HĐ)
     *                          - taxCode         → copy.invoiceTaxCode
     *                          - companyName     → copy.invoiceCompanyName
     *                          - companyAddress  → copy.invoiceAddress
     *                        taxCode blank → copy B2C (clear invoice info).
     *                        null hoặc enabled=false → không áp, copy giữ info
     *                        của source (flow cũ Phase #34.2).
     *                        KHÔNG CHẠM đơn gốc.
     */
    @Transactional
    public PosOrder copyOrderForInvoice(PosOrder source,
                                        Map<Long, BigDecimal> priceOverrides,
                                        Map<Long, Integer> vatOverrides,
                                        String bulkComboMode,
                                        Map<Long, String> comboModeOverrides,
                                        Set<Long> removedItemIds,
                                        com.originaltaste.server.dto.pos.SyncInvoiceRequest.InvoiceOverride invoiceOverride,
                                        boolean bakeBillDiscount,
                                        java.math.BigDecimal invoiceTotal) {
        if (priceOverrides == null) priceOverrides = Collections.emptyMap();
        if (vatOverrides == null) vatOverrides = Collections.emptyMap();
        if (comboModeOverrides == null) comboModeOverrides = Collections.emptyMap();
        final Set<Long> removed = (removedItemIds == null)
                ? Collections.emptySet() : new HashSet<>(removedItemIds);

        if (!cfg.isEnabled()) {
            log.debug("[OrderCopy] Disabled, bỏ qua order #{}", source.getId());
            return null;
        }
        if (Boolean.TRUE.equals(source.getIsCopied())) {
            log.debug("[OrderCopy] source #{} đã là bản copy — bỏ qua", source.getId());
            return null;
        }
        Long srcStoreId = source.getStore() != null ? source.getStore().getId() : null;
        if (!cfg.isSourceStore(srcStoreId)) {
            log.warn("[OrderCopy] Từ chối copy đơn #{} — store {} không phải store nguồn ({})",
                    source.getId(), srcStoreId, cfg.getSourceStoreId());
            return null;
        }

        var existing = orderRepo.findByCopySourceOrderId(source.getId());
        if (existing.isPresent()) {
            PosOrder ex = existing.get();
            boolean issued = ex.getEInvoiceNo() != null && !ex.getEInvoiceNo().isBlank();
            if (issued) {
                log.info("[OrderCopy] source #{} đã có bản copy #{} ĐÃ phát hành hóa đơn — giữ nguyên",
                        source.getId(), ex.getId());
                return ex;
            }
            for (PosOrderItem exItem : itemRepo.findByOrder(ex)) {
                List<PosOrderItemIngredient> exIngs = itemIngRepo.findByOrderItem(exItem);
                if (!exIngs.isEmpty()) itemIngRepo.deleteAll(exIngs);
                itemRepo.delete(exItem);
            }
            orderRepo.delete(ex);
            orderRepo.flush();
            log.info("[OrderCopy] source #{} có bản copy #{} chưa phát hành — xóa, tạo lại theo giá mới",
                    source.getId(), ex.getId());
        }

        Long latestIssued = orderRepo.findMaxEInvoiceIssuedDateBySeries(cfg.getTargetInvoiceSeries(), -1L);
        Long txTime = source.getCreatedAt();
        if (latestIssued != null && txTime != null && txTime < latestIssued) {
            throw new RuntimeException(
                    "Không thể đồng bộ đơn " + source.getOrderCode() + ": đơn giao dịch lúc "
                            + fmtVn(txTime) + ", sớm hơn hóa đơn mới nhất đã phát hành lúc "
                            + fmtVn(latestIssued) + " trong dải " + cfg.getTargetInvoiceSeries()
                            + ". Theo quy định, hóa đơn số sau không được có thời điểm lập sớm hơn "
                            + "số trước, nên không thể xuất hóa đơn cho đơn này.");
        }

        PosShift targetShift = autoShiftService.ensureOpenShiftForTarget();

        User targetUser = userRepo.findById(cfg.getTargetUserId())
                .orElseThrow(() -> new RuntimeException(
                        "Target user (id=" + cfg.getTargetUserId() + ") not found"));

        PosStore targetStore = storeRepo.findById(cfg.getTargetStoreId())
                .orElseThrow(() -> new RuntimeException(
                        "Target store (id=" + cfg.getTargetStoreId() + ") not found"));

        long now = System.currentTimeMillis();

        String copyOrderCode = generateCopyOrderCode(source);
        String newInvoiceToken = UUID.randomUUID().toString().replaceAll("-", "");

        // Phase #35 — Resolve invoice info cho bản copy:
        //   - Nếu invoiceOverride non-null + enabled=true → dùng override
        //     (taxCode blank → copy B2C, xóa hết invoice).
        //   - Nếu không override → dùng info từ source (flow cũ Phase #34.2).
        final boolean overrideOn = invoiceOverride != null
                && Boolean.TRUE.equals(invoiceOverride.getEnabled());
        final String resolvedBuyerName;
        final String resolvedTaxCode;
        final String resolvedCompanyName;
        final String resolvedCompanyAddr;
        if (overrideOn) {
            resolvedBuyerName   = blankToNull(invoiceOverride.getBuyerName());
            resolvedTaxCode     = blankToNull(invoiceOverride.getTaxCode());
            resolvedCompanyName = blankToNull(invoiceOverride.getCompanyName());
            resolvedCompanyAddr = blankToNull(invoiceOverride.getCompanyAddress());
        } else {
            // Flow cũ — lấy từ source
            resolvedBuyerName   = source.getCustomerName();
            resolvedTaxCode     = source.getInvoiceTaxCode();
            resolvedCompanyName = source.getInvoiceCompanyName();
            resolvedCompanyAddr = source.getInvoiceAddress();
        }

        PosOrder copy = PosOrder.builder()
                .orderCode(copyOrderCode)
                .appOrderCode(source.getAppOrderCode())
                .shift(targetShift)
                .createdBy(targetUser)
                .store(targetStore)
                .orderSource(source.getOrderSource())
                .status(PosOrderStatus.COMPLETED)
                .eVoucherId(source.getEVoucherId())
                .eVoucherCode(source.getEVoucherCode())
                .eVoucherDiscountAmount(source.getEVoucherDiscountAmount())
                .totalAmount(source.getTotalAmount())
                .totalVatAmount(source.getTotalVatAmount())
                .discountAmount(source.getDiscountAmount())
                .discountNote(source.getDiscountNote())
                .finalAmount(source.getFinalAmount())
                .platformRate(source.getPlatformRate())
                .platformFeeAmount(source.getPlatformFeeAmount())
                .note(source.getNote())
                .paymentMethod(source.getPaymentMethod())
                .createdAt(source.getCreatedAt() != null ? source.getCreatedAt() : now)
                .updatedAt(now)
                .isCopied(true)
                .copySourceOrderId(source.getId())
                .invoiceToken(newInvoiceToken)
                // Phase #35 — 4 field invoice đã resolve (override ưu tiên)
                .invoiceTaxCode(resolvedTaxCode)
                .invoiceCompanyName(resolvedCompanyName)
                .invoiceAddress(resolvedCompanyAddr)
                .invoiceEmail(source.getInvoiceEmail())
                // Phase #34 — copy customerName + customerPhone sang bản copy
                // để admin eInvoice tra cứu được "đơn copy này của khách nào".
                // Phase #35 — nếu override → customerName=buyerName override
                //            (ViettelEInvoiceService đọc customerName để đặt
                //            "Tên khách hàng" trên HĐ). customerPhone giữ của
                //            source (để tra cứu, không ảnh hưởng HĐ).
                .customerName(resolvedBuyerName)
                .customerPhone(source.getCustomerPhone())
                .build();
        copy = orderRepo.save(copy);

        List<PosOrderItem> allSrcItems = itemRepo.findByOrder(source);

        // Phase #24 — FILTER TRƯỚC loop: loại các item FE đã bỏ khỏi giỏ.
        List<PosOrderItem> srcItems = new ArrayList<>();
        for (PosOrderItem it : allSrcItems) {
            if (removed.contains(it.getId())) {
                log.debug("[OrderCopy] skip item #{} (removed by user in sync sheet)", it.getId());
                continue;
            }
            srcItems.add(it);
        }

        if (allSrcItems.isEmpty()) {
            log.warn("[OrderCopy] source #{} không có item nào — vẫn copy header, " +
                            "nhưng hóa đơn sẽ không phát hành được. Kiểm tra lại flow tạo đơn.",
                    source.getId());
        } else if (srcItems.isEmpty()) {
            // User đã bỏ HẾT món khỏi giỏ sync → không thể tạo bản copy rỗng.
            throw new RuntimeException(
                    "Không có món nào để đồng bộ. Đã bỏ hết món khỏi giỏ.");
        }

        BigDecimal grandTotal = BigDecimal.ZERO;
        BigDecimal grandVat = BigDecimal.ZERO;
        int itemCount = 0, ingCount = 0;
        for (PosOrderItem srcItem : srcItems) {
            // Phase 6.2 — quyết định comboSplitMode cho bản copy:
            // ưu tiên per-item override > bulk override > mode gốc của src.
            String perItemMode = comboModeOverrides.get(srcItem.getId());
            String finalMode;
            if (Boolean.TRUE.equals(srcItem.getIsCombo())) {
                if (perItemMode != null && !perItemMode.isBlank()) {
                    finalMode = perItemMode.toUpperCase();
                } else if (bulkComboMode != null && !bulkComboMode.isBlank()) {
                    finalMode = bulkComboMode.toUpperCase();
                } else {
                    finalMode = srcItem.getComboSplitMode();
                }
            } else {
                finalMode = srcItem.getComboSplitMode();   // null cho món thường
            }

            PosOrderItem copyItem = cloneItem(srcItem, copy, finalMode);

            BigDecimal unit = priceOverrides.get(srcItem.getId());
            if (unit == null) unit = srcItem.getFinalUnitPrice();
            if (unit == null) unit = BigDecimal.ZERO;

            BigDecimal qty = effectiveQuantity(srcItem);
            BigDecimal lineGross = unit.multiply(qty);
            BigDecimal addon = srcItem.getAddonAmount() != null ? srcItem.getAddonAmount() : BigDecimal.ZERO;
            BigDecimal itemGross = lineGross.add(addon);

            // Phase #32 + 2026-12-30 (ý #3) — thứ tự ưu tiên VAT:
            //   1. Override từ sheet sync HĐ (user tap chip chọn)
            //   2. VAT của chính pos_order_item NGUỒN nếu đã set thật (> 0)
            //   3. VAT theo CONFIG sản phẩm/combo (PosProduct.vatPercent) —
            //      "lấy thuế mặc định theo món/template/combo", KHÔNG hardcode 8%
            //   4. defaultVatPercent đọc từ yml (fallback cuối)
            Integer vatOverride = vatOverrides.get(srcItem.getId());
            int vatPct = resolveItemVat(srcItem, vatOverride);

            BigDecimal itemVat = vatPct <= 0 ? BigDecimal.ZERO : itemGross
                    .multiply(BigDecimal.valueOf(vatPct))
                    .divide(BigDecimal.valueOf(100 + vatPct), 0, RoundingMode.HALF_UP);

            copyItem.setFinalUnitPrice(unit);
            copyItem.setVatPercent(vatPct);
            copyItem.setSubtotal(lineGross);
            copyItem.setVatAmount(itemVat);

            grandTotal = grandTotal.add(itemGross);
            grandVat = grandVat.add(itemVat);

            copyItem = itemRepo.save(copyItem);
            itemCount++;

            List<PosOrderItemIngredient> srcIngs = itemIngRepo.findByOrderItem(srcItem);
            if (!srcIngs.isEmpty()) {
                List<PosOrderItemIngredient> ingCopies = new ArrayList<>();
                for (PosOrderItemIngredient srcIng : srcIngs) {
                    ingCopies.add(cloneIngredient(srcIng, copyItem));
                }
                itemIngRepo.saveAll(ingCopies);
                ingCount += ingCopies.size();
            }
        }

        // 2026-12-29 — Giữ nguyên giảm giá trên TỔNG BILL khi copy. Trước đây
        // discountAmount bị reset về 0 → bản copy mất chiết khấu tổng. Nay:
        //   - Lấy discount của source (chiết khấu tổng bill, chưa phân bổ)
        //   - Trừ phần chiết khấu đã BAKED vào từng item (10%/20%/100%/app) —
        //     phần này đã nằm trong finalUnitPrice → grandTotal đã nhỏ, không
        //     trừ lại; chỉ lấy phần "chiết khấu rời" còn dư (voucher / manual
        //     / chiết khấu khách hàng), để ViettelEInvoiceService render thành
        //     1 dòng "Chiết khấu" RIÊNG (selection=3), không phân bổ vào món.
        // 2026-12-30 (Phase #6) — CHỐNG LỆCH 3 NƠI: tổng hóa đơn = SỐ KHÁCH ĐÃ
        // TRẢ (source.finalAmount, đã làm tròn lên nghìn lúc tạo đơn), chứ KHÔNG
        // tự tính lại từ discountAmount gốc. Chiết khấu hiển thị = grandTotal −
        // finalAmount (nguyên đồng) → luôn khớp tuyệt đối: dòng hàng − chiết
        // khấu = tổng, không còn số lẻ, không còn 3 con số khác nhau.
        boolean srcIsApp = source.getOrderSource() != null && source.getOrderSource().isApp();
        BigDecimal billDiscount;
        BigDecimal copyFinal;
        if (srcIsApp) {
            // Đơn app: hóa đơn dùng giá GROSS (trước phí sàn); finalAmount nguồn
            // đã trừ phí sàn nên KHÔNG ép về đó. Giữ logic chiết khấu rời cũ.
            BigDecimal sourceDiscount = source.getDiscountAmount() != null
                    ? source.getDiscountAmount() : BigDecimal.ZERO;
            BigDecimal itemLevelDiscount = computeItemLevelDiscountForSource(source);
            billDiscount = sourceDiscount.subtract(itemLevelDiscount).max(BigDecimal.ZERO);
            if (billDiscount.compareTo(grandTotal) > 0) billDiscount = grandTotal;
            copyFinal = grandTotal.subtract(billDiscount);
        } else {
            BigDecimal paidFinal = source.getFinalAmount() != null
                    ? source.getFinalAmount() : grandTotal;
            // Phase #20 — Ưu tiên tổng HĐ mà sheet gửi (đúng số kế toán duyệt, đã
            // gồm sửa giá món). Nhờ đó nâng giá 45k→50k thì tổng HĐ = 50k, KHÔNG
            // bị ép về 45k rồi đẻ giảm giá 5k. Không có (client cũ) → dùng finalAmount.
            BigDecimal targetTotal =
                    (invoiceTotal != null && invoiceTotal.signum() > 0)
                            ? invoiceTotal.setScale(0, RoundingMode.HALF_UP)
                            : paidFinal;
            copyFinal = targetTotal;
            // Phase #21 — Chiết khấu CHỈ lấy từ chiết khấu THẬT của đơn gốc
            // (voucher / giảm tay), KHÔNG tự đẻ từ chênh lệch làm tròn hay từ việc
            // sửa giá món. Nhờ đó:
            //   - đồng bộ/tách combo đơn 888k → tổng ép đúng 888.000 (catcher cân
            //     phần lẻ vào 1 món), KHÔNG có dòng "giảm giá 1đ".
            //   - sửa giá món lên 900k → tổng = 900.000, KHÔNG có dòng giảm giá.
            //   - đơn có voucher thật → vẫn hiện dòng giảm giá, tổng = số đã trả.
            BigDecimal sourceDiscount = source.getDiscountAmount() != null
                    ? source.getDiscountAmount() : BigDecimal.ZERO;
            BigDecimal itemLevelDiscount = computeItemLevelDiscountForSource(source);
            billDiscount = sourceDiscount.subtract(itemLevelDiscount)
                    .max(BigDecimal.ZERO).setScale(0, RoundingMode.HALF_UP);
            // An toàn: chiết khấu không vượt quá tổng hàng.
            if (billDiscount.compareTo(grandTotal) > 0) billDiscount = grandTotal;
        }

        // Phase #14 — "Bỏ giảm giá": user tắt chiết khấu tổng bill ở sheet rồi tự
        // set lại giá từng món. Khi đó KHÔNG áp chiết khấu: tổng HĐ = đúng tổng giá
        // các món user đã set (grandTotal), không có dòng chiết khấu.
        if (bakeBillDiscount) {
            copyFinal = grandTotal;
            billDiscount = BigDecimal.ZERO;
        }

        copy.setTotalAmount(grandTotal);
        copy.setFinalAmount(copyFinal);
        copy.setTotalVatAmount(grandVat);
        copy.setDiscountAmount(billDiscount);
        // Phase #14 — cờ "bỏ giảm giá": đánh dấu để ViettelEInvoiceService KHÔNG
        // render dòng chiết khấu (và cũng không còn gì để render vì discount = 0).
        copy.setBakeBillDiscount(bakeBillDiscount);
        copy = orderRepo.save(copy);

        log.info("[OrderCopy] Copied order #{} ({}) → #{} ({}) — {} item, {} ingredient — tổng {} (VAT {}) — bulkComboMode={} removed={} invoiceOverride={}",
                source.getId(), source.getOrderCode(),
                copy.getId(), copy.getOrderCode(),
                itemCount, ingCount, grandTotal, grandVat, bulkComboMode, removed.size(),
                overrideOn ? "ON(" + (resolvedTaxCode == null ? "B2C" : "B2B/" + resolvedTaxCode) + ")" : "off");
        return copy;
    }

    /**
     * 2026-12-29 — Tổng chiết khấu đã BAKED vào finalUnitPrice từng item của
     * ĐƠN NGUỒN (10% / 20% / 100% / app discount). Trùng logic với
     * ViettelEInvoiceService.computeItemLevelDiscount, nhưng đọc ở đây trước
     * khi build các copy item để biết phần "chiết khấu rời" phải giữ lại trên
     * total-bill level.
     */
    private BigDecimal computeItemLevelDiscountForSource(PosOrder source) {
        BigDecimal total = BigDecimal.ZERO;
        List<PosOrderItem> items = itemRepo.findByOrder(source);
        if (items == null) return total;
        for (PosOrderItem it : items) {
            BigDecimal def = it.getDefaultPrice()   != null ? it.getDefaultPrice()   : BigDecimal.ZERO;
            BigDecimal fin = it.getFinalUnitPrice() != null ? it.getFinalUnitPrice() : BigDecimal.ZERO;
            BigDecimal diff = def.subtract(fin).max(BigDecimal.ZERO);
            double qty = it.getQuantity() != null ? it.getQuantity() : 0;
            total = total.add(diff.multiply(BigDecimal.valueOf(qty)));
        }
        return total;
    }

    // Phase #32 — xóa hằng VAT_PERCENT=8, thay bằng @Value defaultVatPercent ở trên.

    /**
     * Phase #44 — Luôn trả quantity (số phần). Không trả looseQuantity nữa.
     *
     * Rationale: finalUnitPrice (sau Phase #44) ĐÃ là tổng tiền của 1 phần
     * (FE sync sheet quy đổi từ basePrice + looseQty + defaultDeduct trước khi
     * gửi). Nếu nhân thêm looseQty ở đây sẽ double-count:
     *   125.000 (per 0.25 kg) × 0.25 = 31.250 ❌ (sai)
     *   125.000 × 1 (quantity) = 125.000 ✓
     *
     * Legacy pos_loose_sale_sheet (flow A) cũng OK: finalUnitPrice = r.totalPrice
     * đã là total cho looseQty → × 1 quantity vẫn đúng.
     */
    private static BigDecimal effectiveQuantity(PosOrderItem s) {
        return BigDecimal.valueOf(s.getQuantity() != null ? s.getQuantity() : 0);
    }

    private PosOrderItem cloneItem(PosOrderItem s, PosOrder newOrder) {
        return cloneItem(s, newOrder, s.getComboSplitMode());
    }

    /**
     * Phase 6.2 — overload cho clone item với combo split mode được override.
     */
    private PosOrderItem cloneItem(PosOrderItem s, PosOrder newOrder, String comboSplitModeOverride) {
        return PosOrderItem.builder()
                .order(newOrder)
                .productId(s.getProductId())
                .productName(s.getProductName())
                .productImageUrl(s.getProductImageUrl())
                .categoryName(s.getCategoryName())
                .discountPercent(s.getDiscountPercent())
                .quantity(s.getQuantity())
                .basePrice(s.getBasePrice())
                .defaultPrice(s.getDefaultPrice())
                .finalUnitPrice(s.getFinalUnitPrice())
                .subtotal(s.getSubtotal())
                .vatPercent(s.getVatPercent())
                .vatAmount(s.getVatAmount())
                .addonAmount(s.getAddonAmount())
                .note(s.getNote())
                .looseSale(s.getLooseSale())
                .looseQuantity(s.getLooseQuantity())
                .looseUnit(s.getLooseUnit())
                .looseMainUnit(s.getLooseMainUnit())
                .looseIngredientId(s.getLooseIngredientId())
                .isCombo(s.getIsCombo())
                .comboSplitMode(comboSplitModeOverride)   // Phase 6.2
                .build();
    }

    private PosOrderItemIngredient cloneIngredient(PosOrderItemIngredient s,
                                                   PosOrderItem newItem) {
        return PosOrderItemIngredient.builder()
                .orderItem(newItem)
                .ingredientId(s.getIngredientId())
                .ingredientName(s.getIngredientName())
                .ingredientImageUrl(s.getIngredientImageUrl())
                .ingredientUnit(s.getIngredientUnit())
                // Phase #40 — carry looseUnit (vd "Kg") sang bản copy để HĐ GTGT
                //            hiển thị đúng đơn vị bán lẻ, không phải "Túi" (main unit).
                .ingredientLooseUnit(s.getIngredientLooseUnit())
                .selectedCount(s.getSelectedCount())
                .defaultDeductPerUnit(s.getDefaultDeductPerUnit())
                .unitWeights(s.getUnitWeights())
                .quantityUsed(s.getQuantityUsed())
                .variantId(s.getVariantId())
                .addonPriceSnapshot(s.getAddonPriceSnapshot())
                .addonPriceNet(s.getAddonPriceNet())
                .variantGroupName(s.getVariantGroupName())
                .comboLinePrice(s.getComboLinePrice())
                // 2026-12-30 (ý #3) — comboVatPercent lấy snapshot; nếu thiếu
                // thì resolve theo CONFIG nguyên liệu (PosIngredient.vatPercent),
                // KHÔNG hardcode 8%.
                .comboVatPercent(resolveComboIngredientVat(s))
                .comboInvoiceGroup(s.getComboInvoiceGroup())
                .comboInvoiceGroupQty(s.getComboInvoiceGroupQty())
                .build();
    }

    /**
     * 2026-12-30 (ý #3) — Resolve VAT cho MÓN THƯỜNG khi đồng bộ:
     *   1) override từ sheet → dùng luôn
     *   2) snapshot item.vatPercent nếu đã set thật (> 0)
     *   3) CONFIG sản phẩm: PosProduct.vatPercent (theo productId)
     *   4) defaultVatPercent (yml) — fallback cuối
     * Không còn hardcode 8%; khi thuế thay đổi chỉ cần sửa config sản phẩm.
     */
    private int resolveItemVat(PosOrderItem srcItem, Integer vatOverride) {
        if (vatOverride != null) return vatOverride;
        Integer snap = srcItem.getVatPercent();
        if (snap != null && snap > 0) return snap;
        // Combo: VAT cấp item ít ý nghĩa (mỗi dòng NL có comboVatPercent riêng);
        // vẫn thử lấy config sản phẩm nếu có, else default.
        if (srcItem.getProductId() != null) {
            Integer pv = productRepo.findById(srcItem.getProductId())
                    .map(PosProduct::getVatPercent).orElse(null);
            if (pv != null) return pv;
        }
        // snapshot = 0 (có thể là 0% thật) → tôn trọng nếu không có config.
        if (snap != null) return snap;
        return defaultVatPercent;
    }

    /**
     * 2026-12-30 (ý #3) — Resolve VAT cho 1 dòng NL combo khi đồng bộ:
     *   1) snapshot comboVatPercent nếu có
     *   2) CONFIG nguyên liệu: PosIngredient.vatPercent (theo ingredientId)
     *   3) defaultVatPercent (yml)
     */
    private Integer resolveComboIngredientVat(PosOrderItemIngredient s) {
        if (s.getComboVatPercent() != null) return s.getComboVatPercent();
        if (s.getIngredientId() != null) {
            Integer iv = ingredientRepo.findById(s.getIngredientId())
                    .map(PosIngredient::getVatPercent).orElse(null);
            if (iv != null) return iv;
        }
        return defaultVatPercent;
    }

    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter VN_DT = DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy");
    private static final Pattern LEADING_DIGITS = Pattern.compile("^(\\d+)");

    private static String fmtVn(long epochMs) {
        return Instant.ofEpochMilli(epochMs).atZone(VN_ZONE).format(VN_DT);
    }

    /** Phase #35 — "" / "   " → null; non-blank → trim. */
    private static String blankToNull(String v) {
        if (v == null) return null;
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }

    private String generateCopyOrderCode(PosOrder source) {
        long ts = source.getCreatedAt() != null ? source.getCreatedAt() : System.currentTimeMillis();
        String date = Instant.ofEpochMilli(ts).atZone(VN_ZONE).toLocalDate()
                .format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        String series = cfg.getTargetInvoiceSeries();
        String prefix = "POS-" + series + "-" + date + "-";

        String maxCode = orderRepo.findMaxCopyOrderCodeByPrefix(prefix).orElse(null);
        long next = 1L;
        if (maxCode != null && maxCode.length() > prefix.length()) {
            Matcher m = LEADING_DIGITS.matcher(maxCode.substring(prefix.length()));
            next = (m.find() ? Long.parseLong(m.group(1)) : 0L) + 1L;
        }
        return String.format("POS-%s-%s-%04d", series, date, next);
    }
}
