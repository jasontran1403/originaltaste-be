package com.originaltaste.server.service;

import com.originaltaste.server.config.PosInvoiceCopyConfig;
import com.originaltaste.server.entity.pos.*;
import org.springframework.transaction.annotation.Transactional;
import com.originaltaste.server.repository.pos.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Sync menu từ store nguồn (447HVB, id=6) sang store đích (OT-447HVB, id=9).
 *
 * Chiến lược: upsert theo "natural key":
 *   - PosCategory          : key = name (unique per store)
 *   - PosIngredient        : key = name (per store)
 *   - PosProduct           : key = name + categoryName (per store)
 *   - PosVariant           : key = product + groupName
 *   - PosVariantIngredient : key = variant + ingredient
 *   - PosAppMenu           : key = product + platform
 *
 * Nếu row target đã tồn tại → UPDATE các field dữ liệu (giá, mô tả, flag…).
 * Nếu chưa → INSERT mới.
 * Row target không còn ở source → set isActive = false (soft-delete) để
 *   không phá đơn cũ đã tham chiếu.
 *
 * Trigger:
 *   - Cron 00:00 Asia/Ho_Chi_Minh mỗi ngày → sync đầy đủ.
 *   - Cron mỗi 10 phút trong khung 05:00–23:59 → sync increment (nhanh).
 *   - Có thể gọi tay qua syncNow().
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class PosMenuSyncService {

    private final PosInvoiceCopyConfig       cfg;
    private final PosCategoryRepository      categoryRepo;
    private final PosProductRepository       productRepo;
    private final PosVariantRepository       variantRepo;
    private final PosVariantIngredientRepository variantIngRepo;
    private final PosIngredientRepository    ingredientRepo;
    private final PosAppMenuRepository       appMenuRepo;
    // Phase 6.1 — combo templates + slots phải sync để store đích bán được combo
    private final ComboLineTemplateRepository       comboLineTemplateRepo;
    private final PosVariantTemplateSlotRepository  variantSlotRepo;

    /**
     * Startup sync — catch up nếu có lệch từ phiên trước.
     * Chạy 1 lần duy nhất khi app start.
     */
    @org.springframework.context.event.EventListener(
            org.springframework.boot.context.event.ApplicationReadyEvent.class)
    @Transactional
    public void runOnceOnStartup() {
        if (!cfg.isEnabled()) return;
        try {
            log.info("[MenuSync] ▶ Startup sync…");
            syncNow();
            log.info("[MenuSync] ✓ Startup sync done");
        } catch (Exception e) {
            log.error("[MenuSync] ✗ Startup sync failed", e);
        }
    }

    /**
     * Phase 6.1 — Trigger sync từ API mutation.
     * Mỗi khi store 6 (source) có thao tác menu (tạo/sửa/xóa NL, template,
     * category, product, variant, app menu) → service gọi phương thức này
     * để đẩy change qua store 9 (target).
     *
     * Fault-tolerant: lỗi sync KHÔNG fail API chính. Chỉ log warn.
     * KHÔNG cần cron định kỳ nữa — mỗi mutation tự sync.
     */
    @Transactional
    public void triggerSync() {
        if (!cfg.isEnabled()) return;
        try {
            syncNow();
        } catch (Exception e) {
            log.warn("[MenuSync] triggerSync failed (API vẫn thành công): {}",
                    e.getMessage());
        }
    }

    /**
     * Full sync trong 1 transaction. Thứ tự:
     *   1) ingredient (đứng trước vì variantIngredient cần)
     *   2) category   (trước product)
     *   3) product
     *   4) variant    (sau product)
     *   5) variantIngredient (sau variant + ingredient)
     *   6) appMenu    (sau product)
     */
    @Transactional
    public void syncNow() {
        long srcStore = cfg.getSourceStoreId();
        long dstStore = cfg.getTargetStoreId();

        Map<Long, Long> ingIdMap  = syncIngredients(srcStore, dstStore);
        // Phase 6.1 — template phải sync sau ingredient (cần ingIdMap)
        //            và trước variant_ingredients (variantIng ref templateMember)
        Map<Long, Long> tplIdMap = syncComboLineTemplates(srcStore, dstStore, ingIdMap);
        Map<Long, Long> tplMemIdMap = buildTemplateMemberIdMap(srcStore, dstStore);
        Map<Long, Long> catIdMap  = syncCategories(srcStore, dstStore);
        Map<Long, Long> prodIdMap = syncProducts(srcStore, dstStore, catIdMap);
        Map<Long, Long> varIdMap  = syncVariants(prodIdMap);
        syncVariantIngredients(varIdMap, ingIdMap, tplIdMap, tplMemIdMap);
        // Phase 6.1 — slot cần varIdMap + tplIdMap
        syncVariantTemplateSlots(varIdMap, tplIdMap);
        syncAppMenus(prodIdMap);
    }

    // ─────────────────────────────────────────────────────────────
    // Ingredient
    // ─────────────────────────────────────────────────────────────
    private Map<Long, Long> syncIngredients(long srcStore, long dstStore) {
        List<PosIngredient> src = ingredientRepo.findByStoreId(srcStore);
        List<PosIngredient> dst = ingredientRepo.findByStoreId(dstStore);
        Map<String, PosIngredient> dstByName = new HashMap<>();
        for (PosIngredient i : dst) dstByName.put(i.getName(), i);

        long now = System.currentTimeMillis();
        Map<Long, Long> idMap = new HashMap<>();
        Set<String> srcActiveNames = new HashSet<>();

        for (PosIngredient s : src) {
            boolean srcActive = Boolean.TRUE.equals(s.getIsActive());
            if (srcActive) srcActiveNames.add(s.getName());

            PosIngredient t = dstByName.get(s.getName());
            if (t == null) {
                if (!srcActive) continue;
                t = PosIngredient.builder()
                        .name(s.getName())
                        .imageUrl(s.getImageUrl())
                        .displayOrder(s.getDisplayOrder())
                        .unitPerPack(s.getUnitPerPack())
                        .isActive(true)
                        .createdAt(now)
                        .updatedAt(now)
                        .ingredientType(s.getIngredientType())
                        .addonPrice(s.getAddonPrice())
                        .storeId(dstStore)
                        .unit(s.getUnit())
                        .hotSaleEnabled(s.getHotSaleEnabled())
                        .hotSalesPerBag(s.getHotSalesPerBag())
                        .hotQtyPerSale(s.getHotQtyPerSale())
                        .hotSaleUnit(s.getHotSaleUnit())
                        .looseSaleEnabled(s.getLooseSaleEnabled())
                        .looseUnit(s.getLooseUnit())
                        .build();
            } else {
                t.setImageUrl(s.getImageUrl());
                t.setDisplayOrder(s.getDisplayOrder());
                t.setUnitPerPack(s.getUnitPerPack());
                t.setIsActive(srcActive);
                t.setUpdatedAt(now);
                t.setIngredientType(s.getIngredientType());
                t.setAddonPrice(s.getAddonPrice());
                t.setUnit(s.getUnit());
                t.setHotSaleEnabled(s.getHotSaleEnabled());
                t.setHotSalesPerBag(s.getHotSalesPerBag());
                t.setHotQtyPerSale(s.getHotQtyPerSale());
                t.setHotSaleUnit(s.getHotSaleUnit());
                t.setLooseSaleEnabled(s.getLooseSaleEnabled());
                t.setLooseUnit(s.getLooseUnit());
            }
            t = ingredientRepo.save(t);
            idMap.put(s.getId(), t.getId());
        }
        for (PosIngredient t : dst) {
            if (!srcActiveNames.contains(t.getName()) && Boolean.TRUE.equals(t.getIsActive())) {
                t.setIsActive(false);
                t.setUpdatedAt(now);
                ingredientRepo.save(t);
            }
        }
        return idMap;
    }

    // ─────────────────────────────────────────────────────────────
    // Category
    // ─────────────────────────────────────────────────────────────
    private Map<Long, Long> syncCategories(long srcStore, long dstStore) {
        List<PosCategory> src = categoryRepo.findByStoreId(srcStore);
        List<PosCategory> dst = categoryRepo.findByStoreId(dstStore);
        Map<String, PosCategory> dstByName = new HashMap<>();
        for (PosCategory c : dst) dstByName.put(c.getName(), c);

        long now = System.currentTimeMillis();
        Map<Long, Long> idMap = new HashMap<>();
        Set<String> srcActiveNames = new HashSet<>();

        for (PosCategory s : src) {
            boolean srcActive = Boolean.TRUE.equals(s.getIsActive());
            if (srcActive) srcActiveNames.add(s.getName());

            PosCategory t = dstByName.get(s.getName());
            if (t == null) {
                if (!srcActive) continue;
                t = PosCategory.builder()
                        .name(s.getName())
                        .imageUrl(s.getImageUrl())
                        .displayOrder(s.getDisplayOrder())
                        .isActive(true)
                        .singlePrice(s.getSinglePrice())
                        .createdAt(now)
                        .updatedAt(now)
                        .storeId(dstStore)
                        .build();
            } else {
                t.setImageUrl(s.getImageUrl());
                t.setDisplayOrder(s.getDisplayOrder());
                t.setIsActive(srcActive);
                t.setSinglePrice(s.getSinglePrice());
                t.setUpdatedAt(now);
            }
            t = categoryRepo.save(t);
            idMap.put(s.getId(), t.getId());
        }
        for (PosCategory t : dst) {
            if (!srcActiveNames.contains(t.getName()) && Boolean.TRUE.equals(t.getIsActive())) {
                t.setIsActive(false); t.setUpdatedAt(now);
                categoryRepo.save(t);
            }
        }
        return idMap;
    }

    // ─────────────────────────────────────────────────────────────
    // Product
    // ─────────────────────────────────────────────────────────────
    private Map<Long, Long> syncProducts(long srcStore, long dstStore,
                                         Map<Long, Long> catIdMap) {
        List<PosProduct> src = productRepo.findByStoreId(srcStore);
        List<PosProduct> dst = productRepo.findByStoreId(dstStore);
        // key: name + categoryName
        Map<String, PosProduct> dstByKey = new HashMap<>();
        for (PosProduct p : dst) {
            String cat = p.getCategory() != null ? p.getCategory().getName() : "";
            dstByKey.put(p.getName() + "|" + cat, p);
        }

        long now = System.currentTimeMillis();
        Map<Long, Long> idMap = new HashMap<>();
        // ❖ Track riêng key của source ACTIVE để tính soft-delete chính xác.
        Set<String> srcActiveKeys = new HashSet<>();

        for (PosProduct s : src) {
            String cat = s.getCategory() != null ? s.getCategory().getName() : "";
            String key = s.getName() + "|" + cat;

            boolean srcActive = Boolean.TRUE.equals(s.getIsActive());
            if (srcActive) srcActiveKeys.add(key);

            // Lấy category ở target map theo id source
            PosCategory dstCat = null;
            if (s.getCategory() != null) {
                Long dstCatId = catIdMap.get(s.getCategory().getId());
                if (dstCatId != null) {
                    dstCat = categoryRepo.findById(dstCatId).orElse(null);
                }
            }

            PosProduct t = dstByKey.get(key);
            if (t == null) {
                // Source inactive mà target chưa có → bỏ qua, không tạo mới.
                if (!srcActive) continue;
                t = PosProduct.builder()
                        .name(s.getName())
                        .description(s.getDescription())
                        .basePrice(s.getBasePrice())
                        .isShopeeFood(s.getIsShopeeFood())
                        .isGrabFood(s.getIsGrabFood())
                        .isXanhSm(s.getIsXanhSm())
                        .imageUrl(s.getImageUrl())
                        .vatPercent(s.getVatPercent())
                        .isActive(true)
                        .displayOrder(s.getDisplayOrder())
                        .createdAt(now)
                        .updatedAt(now)
                        .storeId(dstStore)
                        .category(dstCat)
                        .build();
            } else {
                t.setDescription(s.getDescription());
                t.setBasePrice(s.getBasePrice());
                t.setIsShopeeFood(s.getIsShopeeFood());
                t.setIsGrabFood(s.getIsGrabFood());
                t.setIsXanhSm(s.getIsXanhSm());
                t.setImageUrl(s.getImageUrl());
                t.setVatPercent(s.getVatPercent());
                // ❖ Đồng bộ chính xác isActive theo source
                t.setIsActive(srcActive);
                t.setDisplayOrder(s.getDisplayOrder());
                t.setCategory(dstCat);
                t.setUpdatedAt(now);
            }
            t = productRepo.save(t);
            idMap.put(s.getId(), t.getId());
        }
        // Soft-delete target không có trong srcActiveKeys
        for (PosProduct t : dst) {
            String cat = t.getCategory() != null ? t.getCategory().getName() : "";
            String key = t.getName() + "|" + cat;
            if (!srcActiveKeys.contains(key) && Boolean.TRUE.equals(t.getIsActive())) {
                t.setIsActive(false); t.setUpdatedAt(now);
                productRepo.save(t);
            }
        }
        return idMap;
    }

    // ─────────────────────────────────────────────────────────────
    // Variant
    // ─────────────────────────────────────────────────────────────
    private Map<Long, Long> syncVariants(Map<Long, Long> prodIdMap) {
        long now = System.currentTimeMillis();
        Map<Long, Long> idMap = new HashMap<>();

        for (Map.Entry<Long, Long> e : prodIdMap.entrySet()) {
            Long srcProdId = e.getKey();
            Long dstProdId = e.getValue();
            PosProduct srcProd = productRepo.findById(srcProdId).orElse(null);
            PosProduct dstProd = productRepo.findById(dstProdId).orElse(null);
            if (srcProd == null || dstProd == null) continue;

            List<PosVariant> srcVars = variantRepo.findByProduct(srcProd);
            List<PosVariant> dstVars = variantRepo.findByProduct(dstProd);
            Map<String, PosVariant> dstByName = new HashMap<>();
            for (PosVariant v : dstVars) dstByName.put(v.getGroupName(), v);

            Set<String> srcNames = new HashSet<>();
            for (PosVariant s : srcVars) {
                srcNames.add(s.getGroupName());
                PosVariant t = dstByName.get(s.getGroupName());
                if (t == null) {
                    t = PosVariant.builder()
                            .product(dstProd)
                            .groupName(s.getGroupName())
                            .minSelect(s.getMinSelect())
                            .maxSelect(s.getMaxSelect())
                            .allowRepeat(s.getAllowRepeat())
                            .isDefault(s.getIsDefault())
                            .displayOrder(s.getDisplayOrder())
                            .isActive(true)
                            .createdAt(now)
                            .isAddonGroup(s.getIsAddonGroup())
                            .build();
                } else {
                    t.setMinSelect(s.getMinSelect());
                    t.setMaxSelect(s.getMaxSelect());
                    t.setAllowRepeat(s.getAllowRepeat());
                    t.setIsDefault(s.getIsDefault());
                    t.setDisplayOrder(s.getDisplayOrder());
                    t.setIsActive(true);
                    t.setIsAddonGroup(s.getIsAddonGroup());
                }
                t = variantRepo.save(t);
                idMap.put(s.getId(), t.getId());
            }
            for (PosVariant t : dstVars) {
                if (!srcNames.contains(t.getGroupName()) && Boolean.TRUE.equals(t.getIsActive())) {
                    t.setIsActive(false);
                    variantRepo.save(t);
                }
            }
        }
        return idMap;
    }

    // ─────────────────────────────────────────────────────────────
    // VariantIngredient
    // Phase 6.1 — thêm tplIdMap + tplMemIdMap để sync combo fields đúng:
    //   combo_price + combo_invoice_group + combo_invoice_group_qty + template ref.
    // ─────────────────────────────────────────────────────────────
    private void syncVariantIngredients(Map<Long, Long> varIdMap,
                                        Map<Long, Long> ingIdMap,
                                        Map<Long, Long> tplIdMap,
                                        Map<Long, Long> tplMemIdMap) {
        for (Map.Entry<Long, Long> e : varIdMap.entrySet()) {
            PosVariant srcVar = variantRepo.findById(e.getKey()).orElse(null);
            PosVariant dstVar = variantRepo.findById(e.getValue()).orElse(null);
            if (srcVar == null || dstVar == null) continue;

            List<PosVariantIngredient> srcVis = variantIngRepo.findByVariant(srcVar);
            List<PosVariantIngredient> dstVis = variantIngRepo.findByVariant(dstVar);
            Map<Long, PosVariantIngredient> dstByIngId = new HashMap<>();
            for (PosVariantIngredient vi : dstVis) {
                if (vi.getIngredient() != null) dstByIngId.put(vi.getIngredient().getId(), vi);
            }

            Set<Long> srcDstIngIds = new HashSet<>();
            for (PosVariantIngredient s : srcVis) {
                Long srcIngId = s.getIngredient() != null ? s.getIngredient().getId() : null;
                if (srcIngId == null) continue;
                Long dstIngId = ingIdMap.get(srcIngId);
                if (dstIngId == null) continue;
                srcDstIngIds.add(dstIngId);
                PosIngredient dstIng = ingredientRepo.findById(dstIngId).orElse(null);
                if (dstIng == null) continue;

                // Phase 6.1 — map template/templateMember src → dst
                ComboLineTemplate dstTpl = null;
                if (s.getTemplate() != null) {
                    Long dstTplId = tplIdMap.get(s.getTemplate().getId());
                    if (dstTplId != null) {
                        dstTpl = comboLineTemplateRepo.findById(dstTplId).orElse(null);
                    }
                }
                ComboLineTemplateMember dstTplMem = null;
                if (s.getTemplateMember() != null && dstTpl != null) {
                    Long dstMemId = tplMemIdMap.get(s.getTemplateMember().getId());
                    if (dstMemId != null) {
                        for (ComboLineTemplateMember m : dstTpl.getMembers()) {
                            if (m.getId().equals(dstMemId)) { dstTplMem = m; break; }
                        }
                    }
                }

                PosVariantIngredient t = dstByIngId.get(dstIngId);
                if (t == null) {
                    t = PosVariantIngredient.builder()
                            .variant(dstVar)
                            .ingredient(dstIng)
                            .stockDeductPerUnit(s.getStockDeductPerUnit())
                            .maxSelectableCount(s.getMaxSelectableCount())
                            .subGroupTag(s.getSubGroupTag())
                            .subGroupMaxSelect(s.getSubGroupMaxSelect())
                            .displayOrder(s.getDisplayOrder())
                            .addonPriceOverride(s.getAddonPriceOverride())
                            .addonPriceShopee(s.getAddonPriceShopee())
                            .addonPriceGrab(s.getAddonPriceGrab())
                            .addonPriceXanhSm(s.getAddonPriceXanhSm())
                            // Phase 6.1 — combo fields (không copy sẽ làm store 9 không ra dòng HĐ combo)
                            .comboPrice(s.getComboPrice())
                            .comboInvoiceGroup(s.getComboInvoiceGroup())
                            .comboInvoiceGroupQty(s.getComboInvoiceGroupQty())
                            .template(dstTpl)
                            .templateMember(dstTplMem)
                            .build();
                } else {
                    t.setStockDeductPerUnit(s.getStockDeductPerUnit());
                    t.setMaxSelectableCount(s.getMaxSelectableCount());
                    t.setSubGroupTag(s.getSubGroupTag());
                    t.setSubGroupMaxSelect(s.getSubGroupMaxSelect());
                    t.setDisplayOrder(s.getDisplayOrder());
                    t.setAddonPriceOverride(s.getAddonPriceOverride());
                    t.setAddonPriceShopee(s.getAddonPriceShopee());
                    t.setAddonPriceGrab(s.getAddonPriceGrab());
                    t.setAddonPriceXanhSm(s.getAddonPriceXanhSm());
                    // Phase 6.1 — update combo fields
                    t.setComboPrice(s.getComboPrice());
                    t.setComboInvoiceGroup(s.getComboInvoiceGroup());
                    t.setComboInvoiceGroupQty(s.getComboInvoiceGroupQty());
                    t.setTemplate(dstTpl);
                    t.setTemplateMember(dstTplMem);
                }
                variantIngRepo.save(t);
            }
            // Xóa variant-ingredient không còn ở source
            for (PosVariantIngredient t : dstVis) {
                Long ingId = t.getIngredient() != null ? t.getIngredient().getId() : null;
                if (ingId != null && !srcDstIngIds.contains(ingId)) {
                    variantIngRepo.delete(t);
                }
            }
        }
    }

    // ═════════════════════════════════════════════════════════════
    // Phase 6.1 — ComboLineTemplate + members (sync per-store)
    // Key: (store, name). Member key: ingredient (dst phải map qua ingIdMap).
    // ═════════════════════════════════════════════════════════════
    private Map<Long, Long> syncComboLineTemplates(long srcStore, long dstStore,
                                                   Map<Long, Long> ingIdMap) {
        List<ComboLineTemplate> src = comboLineTemplateRepo
                .findAllByStoreIdOrderByIsActiveDescNameAsc(srcStore);
        List<ComboLineTemplate> dst = comboLineTemplateRepo
                .findAllByStoreIdOrderByIsActiveDescNameAsc(dstStore);

        Map<String, ComboLineTemplate> dstByKey = new HashMap<>();
        for (ComboLineTemplate t : dst) {
            dstByKey.put(_tplKey(t), t);
        }
        Set<String> srcKeys = new HashSet<>();
        Map<Long, Long> idMap = new HashMap<>();

        for (ComboLineTemplate s : src) {
            String key = _tplKey(s);
            srcKeys.add(key);
            ComboLineTemplate t = dstByKey.get(key);
            if (t == null) {
                t = ComboLineTemplate.builder()
                        .storeId(dstStore)
                        .name(s.getName())
                        .type(s.getType())
                        .linePrice(s.getLinePrice())
                        .vatPercent(s.getVatPercent())
                        .groupQty(s.getGroupQty())
                        .isActive(Boolean.TRUE.equals(s.getIsActive()))
                        .members(new ArrayList<>())
                        .build();
                t = comboLineTemplateRepo.save(t);
            } else {
                t.setType(s.getType());
                t.setLinePrice(s.getLinePrice());
                t.setVatPercent(s.getVatPercent());
                t.setGroupQty(s.getGroupQty());
                t.setIsActive(Boolean.TRUE.equals(s.getIsActive()));
            }
            _syncTemplateMembers(s, t, ingIdMap);
            t = comboLineTemplateRepo.save(t);
            idMap.put(s.getId(), t.getId());
        }
        // Soft delete template ở dst không còn ở src
        for (ComboLineTemplate t : dst) {
            if (!srcKeys.contains(_tplKey(t)) && Boolean.TRUE.equals(t.getIsActive())) {
                t.setIsActive(false);
                comboLineTemplateRepo.save(t);
            }
        }
        return idMap;
    }

    private String _tplKey(ComboLineTemplate t) {
        return (t.getType() != null ? t.getType().name() : "SINGLE") + "||" + t.getName();
    }

    /** Sync members của 1 template (hard delete/insert — member không tham chiếu ngoài). */
    private void _syncTemplateMembers(ComboLineTemplate src, ComboLineTemplate dst,
                                      Map<Long, Long> ingIdMap) {
        Map<Long, ComboLineTemplateMember> dstByIngId = new HashMap<>();
        for (ComboLineTemplateMember m : dst.getMembers()) {
            if (m.getIngredient() != null) dstByIngId.put(m.getIngredient().getId(), m);
        }
        Set<Long> seenDstIngIds = new HashSet<>();
        for (ComboLineTemplateMember sMem : src.getMembers()) {
            Long srcIngId = sMem.getIngredient() != null ? sMem.getIngredient().getId() : null;
            if (srcIngId == null) continue;
            Long dstIngId = ingIdMap.get(srcIngId);
            if (dstIngId == null) continue;
            seenDstIngIds.add(dstIngId);
            PosIngredient dstIng = ingredientRepo.findById(dstIngId).orElse(null);
            if (dstIng == null) continue;
            ComboLineTemplateMember tMem = dstByIngId.get(dstIngId);
            if (tMem == null) {
                tMem = ComboLineTemplateMember.builder()
                        .template(dst)
                        .ingredient(dstIng)
                        .quantityPerPortion(sMem.getQuantityPerPortion())
                        .linePriceShare(sMem.getLinePriceShare())
                        .displayOrder(sMem.getDisplayOrder())
                        .invoiceNameOverride(sMem.getInvoiceNameOverride())
                        .vatPercent(sMem.getVatPercent())
                        .build();
                dst.getMembers().add(tMem);
            } else {
                tMem.setQuantityPerPortion(sMem.getQuantityPerPortion());
                tMem.setLinePriceShare(sMem.getLinePriceShare());
                tMem.setDisplayOrder(sMem.getDisplayOrder());
                tMem.setInvoiceNameOverride(sMem.getInvoiceNameOverride());
                tMem.setVatPercent(sMem.getVatPercent());
            }
        }
        // Loại member không còn ở src (orphanRemoval tự dọn DB khi save template)
        dst.getMembers().removeIf(m ->
                m.getIngredient() == null || !seenDstIngIds.contains(m.getIngredient().getId()));
    }

    /**
     * Build map src.member.id → dst.member.id — dùng ở syncVariantIngredients
     * để gán template_member_id đúng của store đích.
     * Match theo (template key, ingredient src→dst qua ingIdMap).
     * Chạy SAU syncComboLineTemplates.
     */
    private Map<Long, Long> buildTemplateMemberIdMap(long srcStore, long dstStore) {
        Map<Long, Long> ingIdMap = new HashMap<>();
        // Rebuild ingIdMap từ name (NL cùng name per store sau sync)
        List<PosIngredient> srcIngs = ingredientRepo.findByStoreId(srcStore);
        List<PosIngredient> dstIngs = ingredientRepo.findByStoreId(dstStore);
        Map<String, Long> dstIngByName = new HashMap<>();
        for (PosIngredient i : dstIngs) dstIngByName.put(i.getName(), i.getId());
        for (PosIngredient i : srcIngs) {
            Long dstId = dstIngByName.get(i.getName());
            if (dstId != null) ingIdMap.put(i.getId(), dstId);
        }

        List<ComboLineTemplate> srcTpls = comboLineTemplateRepo
                .findAllByStoreIdOrderByIsActiveDescNameAsc(srcStore);
        List<ComboLineTemplate> dstTpls = comboLineTemplateRepo
                .findAllByStoreIdOrderByIsActiveDescNameAsc(dstStore);
        Map<String, ComboLineTemplate> dstByKey = new HashMap<>();
        for (ComboLineTemplate t : dstTpls) dstByKey.put(_tplKey(t), t);

        Map<Long, Long> memIdMap = new HashMap<>();
        for (ComboLineTemplate s : srcTpls) {
            ComboLineTemplate d = dstByKey.get(_tplKey(s));
            if (d == null) continue;
            Map<Long, Long> dstMemByIngId = new HashMap<>();
            for (ComboLineTemplateMember dm : d.getMembers()) {
                if (dm.getIngredient() != null)
                    dstMemByIngId.put(dm.getIngredient().getId(), dm.getId());
            }
            for (ComboLineTemplateMember sm : s.getMembers()) {
                if (sm.getIngredient() == null) continue;
                Long dstIngId = ingIdMap.get(sm.getIngredient().getId());
                if (dstIngId == null) continue;
                Long dstMemId = dstMemByIngId.get(dstIngId);
                if (dstMemId != null) memIdMap.put(sm.getId(), dstMemId);
            }
        }
        return memIdMap;
    }

    /**
     * Phase 6.1 — Sync pos_variant_template_slot: mỗi variant đích phải có cùng
     * danh sách slot với variant nguồn, trỏ vào template của store đích.
     */
    private void syncVariantTemplateSlots(Map<Long, Long> varIdMap,
                                          Map<Long, Long> tplIdMap) {
        for (Map.Entry<Long, Long> e : varIdMap.entrySet()) {
            PosVariant srcVar = variantRepo.findById(e.getKey()).orElse(null);
            PosVariant dstVar = variantRepo.findById(e.getValue()).orElse(null);
            if (srcVar == null || dstVar == null) continue;

            List<PosVariantTemplateSlot> srcSlots = variantSlotRepo.findByVariant(srcVar);
            List<PosVariantTemplateSlot> dstSlots = variantSlotRepo.findByVariant(dstVar);

            // Hard replace: xóa hết dst slots rồi tạo lại (slot structure nhẹ,
            // không có ref ngoài vào nó → an toàn).
            variantSlotRepo.deleteAll(dstSlots);
            variantSlotRepo.flush();
            for (PosVariantTemplateSlot s : srcSlots) {
                if (s.getTemplate() == null) continue;
                Long dstTplId = tplIdMap.get(s.getTemplate().getId());
                if (dstTplId == null) continue;
                ComboLineTemplate dstTpl = comboLineTemplateRepo.findById(dstTplId).orElse(null);
                if (dstTpl == null) continue;
                variantSlotRepo.save(PosVariantTemplateSlot.builder()
                        .variant(dstVar)
                        .template(dstTpl)
                        .overrideQty(s.getOverrideQty())
                        .maxSelect(s.getMaxSelect())
                        .displayOrder(s.getDisplayOrder())
                        .build());
            }
        }
    }

    // ─────────────────────────────────────────────────────────────
    // AppMenu
    // ─────────────────────────────────────────────────────────────
    private void syncAppMenus(Map<Long, Long> prodIdMap) {
        for (Map.Entry<Long, Long> e : prodIdMap.entrySet()) {
            PosProduct srcProd = productRepo.findById(e.getKey()).orElse(null);
            PosProduct dstProd = productRepo.findById(e.getValue()).orElse(null);
            if (srcProd == null || dstProd == null) continue;

            List<PosAppMenu> srcMenus = appMenuRepo.findByProduct(srcProd);
            List<PosAppMenu> dstMenus = appMenuRepo.findByProduct(dstProd);
            Map<String, PosAppMenu> dstByPlat = new HashMap<>();
            for (PosAppMenu m : dstMenus) {
                if (m.getPlatform() != null) dstByPlat.put(m.getPlatform().name(), m);
            }

            Set<String> srcPlats = new HashSet<>();
            for (PosAppMenu s : srcMenus) {
                if (s.getPlatform() == null) continue;
                srcPlats.add(s.getPlatform().name());
                PosAppMenu t = dstByPlat.get(s.getPlatform().name());
                if (t == null) {
                    t = PosAppMenu.builder()
                            .product(dstProd)
                            .platform(s.getPlatform())
                            .price(s.getPrice())
                            .isActive(Boolean.TRUE.equals(s.getIsActive()))
                            .build();
                } else {
                    t.setPrice(s.getPrice());
                    t.setIsActive(Boolean.TRUE.equals(s.getIsActive()));
                }
                appMenuRepo.save(t);
            }
            for (PosAppMenu t : dstMenus) {
                if (t.getPlatform() != null
                        && !srcPlats.contains(t.getPlatform().name())
                        && Boolean.TRUE.equals(t.getIsActive())) {
                    t.setIsActive(false);
                    appMenuRepo.save(t);
                }
            }
        }
    }
}