package com.originaltaste.server.service;

import com.originaltaste.server.dto.pos.ComboLineTemplateResponse;
import com.originaltaste.server.dto.pos.CreateComboLineTemplateRequest;
import com.originaltaste.server.entity.pos.ComboLineTemplate;
import com.originaltaste.server.entity.pos.ComboLineTemplateMember;
import com.originaltaste.server.entity.pos.PosIngredient;
import com.originaltaste.server.entity.pos.TemplateType;
import com.originaltaste.server.repository.pos.ComboLineTemplateRepository;
import com.originaltaste.server.repository.pos.PosIngredientRepository;
import com.originaltaste.server.repository.pos.PosVariantIngredientRepository;
import com.originaltaste.server.repository.pos.PosVariantTemplateSlotRepository;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ComboLineTemplateService {

    private final ComboLineTemplateRepository repo;
    private final PosIngredientRepository ingredientRepo;
    private final PosVariantIngredientRepository variantIngredientRepo;
    private final PosVariantTemplateSlotRepository variantSlotRepo;
    // Phase 6.1 — trigger sync store 6 → store 9 sau mỗi mutation template
    private final PosMenuSyncService posMenuSyncService;

    /** Schedule sync after transaction commit (fault-tolerant). */
    private void _scheduleMenuSyncAfterCommit() {
        if (org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(
                            new org.springframework.transaction.support.TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    try { posMenuSyncService.triggerSync(); }
                                    catch (Exception ignored) {}
                                }
                            });
        } else {
            try { posMenuSyncService.triggerSync(); } catch (Exception ignored) {}
        }
    }

    @Transactional(readOnly = true)
    public List<ComboLineTemplateResponse> list(boolean includeInactive, TemplateType type,
                                                Long storeId) {
        // Phase 6.1 — scope theo store. Nếu storeId == null (vd admin console cũ), fallback về list tất cả.
        List<ComboLineTemplate> all;
        if (storeId != null) {
            all = includeInactive
                    ? repo.findAllByStoreIdOrderByIsActiveDescNameAsc(storeId)
                    : repo.findAllByStoreIdAndIsActiveTrueOrderByNameAsc(storeId);
        } else {
            all = includeInactive
                    ? repo.findAllByOrderByIsActiveDescNameAsc()
                    : repo.findAllByIsActiveTrueOrderByNameAsc();
        }
        // Lọc theo type nếu có
        if (type != null) {
            all = all.stream().filter(t -> type.equals(t.getType()))
                    .collect(Collectors.toList());
        }
        Set<Long> inUseIds = new HashSet<>();
        for (ComboLineTemplate t : all) {
            if (isInUse(t.getId())) inUseIds.add(t.getId());
        }
        return all.stream().map(t -> toResponse(t, inUseIds.contains(t.getId())))
                .collect(Collectors.toList());
    }

    /** Overload giữ cho controller cũ chưa truyền storeId. */
    @Transactional(readOnly = true)
    public List<ComboLineTemplateResponse> list(boolean includeInactive, TemplateType type) {
        return list(includeInactive, type, null);
    }

    @Transactional(readOnly = true)
    public ComboLineTemplateResponse get(Long id) {
        ComboLineTemplate t = repo.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Template " + id));
        return toResponse(t, isInUse(id));
    }

    private boolean isInUse(Long templateId) {
        return variantIngredientRepo.existsByTemplate_Id(templateId)
                || variantSlotRepo.existsByTemplate_Id(templateId);
    }

    @Transactional
    public ComboLineTemplateResponse create(CreateComboLineTemplateRequest req) {
        return create(req, null);
    }

    @Transactional
    public ComboLineTemplateResponse create(CreateComboLineTemplateRequest req, Long storeId) {
        TemplateType type = req.getType() != null ? req.getType() : TemplateType.SINGLE;
        validate(req, type);
        ComboLineTemplate t = ComboLineTemplate.builder()
                .storeId(storeId)
                .name(req.getName().trim())
                .type(type)
                .linePrice(nz(req.getLinePrice()))
                .vatPercent(req.getVatPercent())
                .groupQty(req.getGroupQty())
                .isActive(req.getIsActive() != null ? req.getIsActive() : true)
                .members(new ArrayList<>())
                .build();
        applyMembers(t, req.getMembers(), type);
        t = repo.save(t);
        _scheduleMenuSyncAfterCommit();
        return toResponse(t, false);
    }

    /**
     * Phase 6.1 — Tự tạo 1 SINGLE template khi admin tạo nguyên liệu POS mới.
     * Tên = tên NL; 1 member chính nó, qty=1, price=0 (admin set sau).
     * storeId = ing.storeId để scope theo store.
     * Idempotent: nếu store đã có SINGLE template cho NL này rồi → skip, trả về cái cũ.
     */
    @Transactional
    public ComboLineTemplate autoCreateSingleForIngredient(PosIngredient ing) {
        // Chống dup: nếu store của NL đã có SINGLE với đúng ingredient này → skip.
        if (ing.getStoreId() != null) {
            List<ComboLineTemplate> existing = repo
                    .findAllByStoreIdOrderByIsActiveDescNameAsc(ing.getStoreId());
            for (ComboLineTemplate t0 : existing) {
                if (t0.getType() == TemplateType.SINGLE
                        && t0.getMembers() != null
                        && t0.getMembers().size() == 1
                        && t0.getMembers().get(0).getIngredient().getId().equals(ing.getId())) {
                    return t0; // đã có — không tạo mới
                }
            }
        }
        ComboLineTemplate t = ComboLineTemplate.builder()
                .storeId(ing.getStoreId())
                .name(ing.getName())
                .type(TemplateType.SINGLE)
                .linePrice(BigDecimal.ZERO)
                .vatPercent(ing.getVatPercent())
                .isActive(true)
                .members(new ArrayList<>())
                .build();
        ComboLineTemplateMember m = ComboLineTemplateMember.builder()
                .template(t)
                .ingredient(ing)
                .quantityPerPortion(BigDecimal.ONE)
                .linePriceShare(BigDecimal.ZERO)
                .displayOrder(0)
                .build();
        t.getMembers().add(m);
        return repo.save(t);
    }

    @Transactional
    public ComboLineTemplateResponse update(Long id, CreateComboLineTemplateRequest req) {
        ComboLineTemplate t = repo.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Template " + id));
        TemplateType type = req.getType() != null ? req.getType() : t.getType();
        validate(req, type);
        boolean inUse = isInUse(id);
        // Phase #21 — SINGLE inUse: khóa như cũ (chỉ 1 member, không cho add/remove).
        // GROUP/POOL inUse: CHO PHÉP add/remove member (dùng mergeMembers).
        //   Đơn cũ đã snapshot NL + giá vào pos_order_item_ingredient lúc tạo đơn,
        //   nên thêm/bớt NL trong template KHÔNG ảnh hưởng HĐ của đơn cũ.
        //   KHÔNG cho đổi type (tránh đổi GROUP ↔ POOL ↔ SINGLE khi inUse → logic lệch).
        TemplateType curType = t.getType() != null ? t.getType() : TemplateType.SINGLE;
        boolean lockMembers = inUse && curType == TemplateType.SINGLE;
        if (lockMembers) {
            // SINGLE đang dùng: chỉ cho sửa tên/giá/vat/isActive + giá+SL member có sẵn.
            t.setName(req.getName().trim());
            t.setLinePrice(nz(req.getLinePrice()));
            t.setVatPercent(req.getVatPercent());
            t.setGroupQty(req.getGroupQty());
            if (req.getIsActive() != null) t.setIsActive(req.getIsActive());
            Map<Long, CreateComboLineTemplateRequest.MemberInput> byIngId = new HashMap<>();
            if (req.getMembers() != null) {
                for (var mi : req.getMembers()) {
                    if (mi.getIngredientId() != null) byIngId.put(mi.getIngredientId(), mi);
                }
            }
            for (ComboLineTemplateMember m : t.getMembers()) {
                var mi = byIngId.get(m.getIngredient().getId());
                if (mi != null) {
                    m.setQuantityPerPortion(nz(mi.getQuantityPerPortion()));
                    m.setLinePriceShare(nz(mi.getLinePriceShare()));
                    m.setInvoiceNameOverride(mi.getInvoiceNameOverride());
                    // SINGLE không dùng VAT per-member.
                    m.setVatPercent(null);
                    if (mi.getDisplayOrder() != null) m.setDisplayOrder(mi.getDisplayOrder());
                    // Phase 7 — giá app (null = fallback về linePriceShare)
                    m.setLinePriceShareShopee(mi.getLinePriceShareShopee());
                    m.setLinePriceShareGrab(mi.getLinePriceShareGrab());
                    m.setLinePriceShareXanhSm(mi.getLinePriceShareXanhSm());
                }
            }
        } else {
            // GROUP/POOL (inUse hay không): cho add/remove member qua mergeMembers.
            // notInUse: cũng cho đổi type.
            t.setName(req.getName().trim());
            if (!inUse) t.setType(type);  // Phase #21 — không cho đổi type khi inUse.
            t.setLinePrice(nz(req.getLinePrice()));
            t.setVatPercent(req.getVatPercent());
            t.setGroupQty(req.getGroupQty());
            if (req.getIsActive() != null) t.setIsActive(req.getIsActive());
            // Phase 8 fix — merge-by-ingredientId thay vì clear+insert.
            // Clear+insert gây UK violation (template_id, ingredient_id) vì Hibernate
            // flush INSERT trước DELETE, đụng unique constraint UKmobvs5ptoue1iuhv2yvbosc8m.
            mergeMembers(t, req.getMembers(), inUse ? curType : type);
        }
        t = repo.save(t);
        _scheduleMenuSyncAfterCommit();
        return toResponse(t, inUse);
    }

    /**
     * Phase 6.1 — Batch tạo SINGLE template cho mọi NL active của 1 store.
     * Scope theo storeId: không động vào store khác.
     * Chỉ backfill NL active (isActive=true); NL soft delete bỏ qua.
     * Chống dup: 1 (store, NL) chỉ có tối đa 1 SINGLE active — nếu đã có, skip.
     *
     * @param storeId nếu null → chạy cho MỌI store (admin super)
     */
    @Transactional
    public Map<String, Integer> batchAutoCreateSinglesForAllIngredients(Long storeId) {
        List<PosIngredient> all = ingredientRepo.findAll().stream()
                .filter(i -> Boolean.TRUE.equals(i.getIsActive()))
                .filter(i -> storeId == null || storeId.equals(i.getStoreId()))
                .collect(Collectors.toList());

        // Map: storeId → Set<ingredientId đã có SINGLE active>
        Map<Long, Set<Long>> hasSingleByStore = new HashMap<>();
        List<ComboLineTemplate> scanTemplates = storeId != null
                ? repo.findAllByStoreIdOrderByIsActiveDescNameAsc(storeId)
                : repo.findAll();
        for (ComboLineTemplate t : scanTemplates) {
            if (t.getType() != TemplateType.SINGLE) continue;
            if (!Boolean.TRUE.equals(t.getIsActive())) continue;
            if (t.getMembers() == null || t.getMembers().size() != 1) continue; // chỉ coi SINGLE đúng chuẩn 1 member
            Long sid = t.getStoreId();
            if (sid == null) continue;
            hasSingleByStore.computeIfAbsent(sid, k -> new HashSet<>())
                    .add(t.getMembers().get(0).getIngredient().getId());
        }
        int created = 0, skipped = 0;
        for (PosIngredient ing : all) {
            Set<Long> hasSet = hasSingleByStore.getOrDefault(
                    ing.getStoreId(), Collections.emptySet());
            if (hasSet.contains(ing.getId())) { skipped++; continue; }
            autoCreateSingleForIngredient(ing);
            created++;
        }
        Map<String, Integer> result = new LinkedHashMap<>();
        result.put("created", created);
        result.put("skipped", skipped);
        result.put("totalIngredients", all.size());
        _scheduleMenuSyncAfterCommit();
        return result;
    }

    /** Overload cũ — admin super chạy cho mọi store. */
    @Transactional
    public Map<String, Integer> batchAutoCreateSinglesForAllIngredients() {
        return batchAutoCreateSinglesForAllIngredients(null);
    }

    /**
     * Phase 6.1 — Cleanup khi admin xóa (soft delete) NL.
     * Luồng:
     *   1. Tìm mọi template có member trỏ vào NL này.
     *   2. Remove member đó (hard delete member — orphanRemoval sẽ dọn DB).
     *   3. Nếu template còn 0 member → soft delete template (isActive=false).
     *   4. Nếu template là SINGLE (vốn 1 member) → chắc chắn bị soft delete ở (3).
     *
     * KHÔNG hard delete template để giữ reference cho variant/order cũ nếu có.
     */
    @Transactional
    public Map<String, Integer> onIngredientDeleted(Long ingredientId) {
        int memberRemoved = 0, templateSoftDeleted = 0;
        List<ComboLineTemplate> affected = repo.findAllContainingIngredient(ingredientId);
        for (ComboLineTemplate t : affected) {
            boolean removedHere = t.getMembers().removeIf(m -> {
                boolean match = m.getIngredient() != null
                        && ingredientId.equals(m.getIngredient().getId());
                return match;
            });
            if (removedHere) memberRemoved++;
            if (t.getMembers().isEmpty() && Boolean.TRUE.equals(t.getIsActive())) {
                t.setIsActive(false);
                templateSoftDeleted++;
            }
            repo.save(t);
        }
        Map<String, Integer> result = new LinkedHashMap<>();
        result.put("templatesAffected", affected.size());
        result.put("membersRemoved", memberRemoved);
        result.put("templatesSoftDeleted", templateSoftDeleted);
        return result;
    }

    /**
     * Phase 6.1 — Thêm 1 ingredient làm member mới vào POOL template (cho phép
     * cả khi inUse, vì add thêm không ảnh hưởng combo đang dùng).
     * GROUP: cũng cho add, nhưng cần admin tự chia lại linePriceShare.
     * SINGLE: reject (chỉ được 1 member).
     */
    @Transactional
    public ComboLineTemplateResponse addMember(Long templateId,
                                               CreateComboLineTemplateRequest.MemberInput mi) {
        ComboLineTemplate t = repo.findById(templateId)
                .orElseThrow(() -> new EntityNotFoundException("Template " + templateId));
        if (t.getType() == TemplateType.SINGLE) {
            throw new IllegalArgumentException("Template SINGLE không thể thêm member");
        }
        if (mi == null || mi.getIngredientId() == null) {
            throw new IllegalArgumentException("Thiếu ingredientId");
        }
        // Chống trùng
        boolean dup = t.getMembers().stream()
                .anyMatch(m -> m.getIngredient().getId().equals(mi.getIngredientId()));
        if (dup) {
            throw new IllegalArgumentException(
                    "Ingredient " + mi.getIngredientId() + " đã có trong template");
        }
        PosIngredient ing = ingredientRepo.findById(mi.getIngredientId())
                .orElseThrow(() -> new EntityNotFoundException(
                        "Ingredient " + mi.getIngredientId()));
        int maxOrder = t.getMembers().stream()
                .mapToInt(m -> m.getDisplayOrder() != null ? m.getDisplayOrder() : 0)
                .max().orElse(-1);
        ComboLineTemplateMember m = ComboLineTemplateMember.builder()
                .template(t)
                .ingredient(ing)
                .quantityPerPortion(nz(mi.getQuantityPerPortion(), BigDecimal.ONE))
                .linePriceShare(nz(mi.getLinePriceShare()))
                .displayOrder(mi.getDisplayOrder() != null ? mi.getDisplayOrder() : maxOrder + 1)
                .invoiceNameOverride(t.getType() == TemplateType.POOL
                        ? mi.getInvoiceNameOverride() : null)
                // Phase 6.1 — POOL bắt buộc có VAT; default 8% nếu client không gửi.
                .vatPercent(t.getType() == TemplateType.POOL
                        ? (mi.getVatPercent() != null ? mi.getVatPercent() : 8)
                        : null)
                // Phase 7 — giá app (null = fallback về linePriceShare)
                .linePriceShareShopee(mi.getLinePriceShareShopee())
                .linePriceShareGrab(mi.getLinePriceShareGrab())
                .linePriceShareXanhSm(mi.getLinePriceShareXanhSm())
                .build();
        t.getMembers().add(m);
        t = repo.save(t);
        _scheduleMenuSyncAfterCommit();
        return toResponse(t, isInUse(templateId));
    }

    @Transactional
    public void delete(Long id) {
        if (isInUse(id)) {
            throw new IllegalStateException(
                    "Template đang được sử dụng, không thể xóa. Hãy đặt isActive=false để ẩn.");
        }
        repo.deleteById(id);
        _scheduleMenuSyncAfterCommit();
    }

    // ─── Helpers ───────────────────────────────────────────────────────────

    private void validate(CreateComboLineTemplateRequest req, TemplateType type) {
        if (req.getName() == null || req.getName().trim().isEmpty())
            throw new IllegalArgumentException("Tên template không được trống");
        if (req.getMembers() == null || req.getMembers().isEmpty())
            throw new IllegalArgumentException("Template phải có ít nhất 1 nguyên liệu");
        if (type == TemplateType.SINGLE && req.getMembers().size() > 1)
            throw new IllegalArgumentException("Template SINGLE chỉ được có 1 nguyên liệu");
        // Chống trùng ingredient trong cùng template
        Set<Long> seen = new HashSet<>();
        for (var m : req.getMembers()) {
            if (m.getIngredientId() == null)
                throw new IllegalArgumentException("Thiếu ingredientId trong member");
            if (!seen.add(m.getIngredientId()))
                throw new IllegalArgumentException(
                        "Ingredient " + m.getIngredientId() + " bị trùng trong template");
        }
        // GROUP: tổng share = linePrice (nếu admin có nhập share)
        if (type == TemplateType.GROUP) {
            BigDecimal sumShare = req.getMembers().stream()
                    .map(mi -> nz(mi.getLinePriceShare()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (sumShare.signum() > 0 && nz(req.getLinePrice()).signum() > 0
                    && sumShare.compareTo(nz(req.getLinePrice())) != 0) {
                throw new IllegalArgumentException(
                        "GROUP: tổng giá member (" + sumShare + ") phải = linePrice ("
                                + req.getLinePrice() + ")");
            }
        }
        // POOL: mỗi member có giá riêng (linePriceShare), không ràng buộc tổng.
    }

    /**
     * Phase 8 — Merge delta cho template notInUse.
     * Khác applyMembers (chỉ dùng cho CREATE): giữ nguyên member đã có cùng ingredientId
     * → update field tại chỗ, chỉ remove member bị loại khỏi input + add member mới.
     * Tránh pattern clear-then-insert đụng unique constraint (template_id, ingredient_id)
     * khi Hibernate flush INSERT trước DELETE.
     */
    private void mergeMembers(ComboLineTemplate t,
                              List<CreateComboLineTemplateRequest.MemberInput> in,
                              TemplateType type) {
        if (in == null) return;
        // 1. Map member đang có theo ingredientId
        Map<Long, ComboLineTemplateMember> existingByIng = new HashMap<>();
        for (ComboLineTemplateMember m : t.getMembers()) {
            if (m.getIngredient() != null) {
                existingByIng.put(m.getIngredient().getId(), m);
            }
        }
        // 2. Danh sách ingredientId mong muốn (giữ thứ tự input)
        Set<Long> desiredIngIds = new LinkedHashSet<>();
        for (var mi : in) {
            if (mi.getIngredientId() != null) desiredIngIds.add(mi.getIngredientId());
        }
        // 3. Remove member không còn trong input (orphanRemoval dọn DB)
        t.getMembers().removeIf(m -> m.getIngredient() == null
                || !desiredIngIds.contains(m.getIngredient().getId()));

        // 4. GROUP default: nếu admin không nhập share nào → dồn full linePrice vào member đầu
        boolean anyGroupPriceSet = in.stream()
                .anyMatch(mi -> nz(mi.getLinePriceShare()).signum() > 0);

        int order = 0;
        for (int i = 0; i < in.size(); i++) {
            var mi = in.get(i);
            BigDecimal share = nz(mi.getLinePriceShare());
            if (type == TemplateType.GROUP && !anyGroupPriceSet && i == 0) {
                share = nz(t.getLinePrice());
            }
            int effectiveOrder = mi.getDisplayOrder() != null ? mi.getDisplayOrder() : order++;
            Integer effectiveVat = type == TemplateType.POOL
                    ? (mi.getVatPercent() != null ? mi.getVatPercent() : 8) : null;
            String effectiveInvName = type == TemplateType.POOL
                    ? mi.getInvoiceNameOverride() : null;

            ComboLineTemplateMember existing = existingByIng.get(mi.getIngredientId());
            if (existing != null) {
                // Update in-place
                existing.setQuantityPerPortion(nz(mi.getQuantityPerPortion(), BigDecimal.ONE));
                existing.setLinePriceShare(share);
                existing.setDisplayOrder(effectiveOrder);
                existing.setInvoiceNameOverride(effectiveInvName);
                existing.setVatPercent(effectiveVat);
                existing.setLinePriceShareShopee(mi.getLinePriceShareShopee());
                existing.setLinePriceShareGrab(mi.getLinePriceShareGrab());
                existing.setLinePriceShareXanhSm(mi.getLinePriceShareXanhSm());
            } else {
                // Add mới
                PosIngredient ing = ingredientRepo.findById(mi.getIngredientId())
                        .orElseThrow(() -> new EntityNotFoundException(
                                "Ingredient " + mi.getIngredientId()));
                ComboLineTemplateMember m = ComboLineTemplateMember.builder()
                        .template(t)
                        .ingredient(ing)
                        .quantityPerPortion(nz(mi.getQuantityPerPortion(), BigDecimal.ONE))
                        .linePriceShare(share)
                        .displayOrder(effectiveOrder)
                        .invoiceNameOverride(effectiveInvName)
                        .vatPercent(effectiveVat)
                        .linePriceShareShopee(mi.getLinePriceShareShopee())
                        .linePriceShareGrab(mi.getLinePriceShareGrab())
                        .linePriceShareXanhSm(mi.getLinePriceShareXanhSm())
                        .build();
                t.getMembers().add(m);
            }
        }
    }

    private void applyMembers(ComboLineTemplate t,
                              List<CreateComboLineTemplateRequest.MemberInput> in,
                              TemplateType type) {
        if (in == null) return;
        int order = 0;
        // GROUP: nếu admin không nhập share nào → dồn full linePrice vào member đầu
        boolean anyGroupPriceSet = in.stream()
                .anyMatch(mi -> nz(mi.getLinePriceShare()).signum() > 0);
        for (int i = 0; i < in.size(); i++) {
            var mi = in.get(i);
            PosIngredient ing = ingredientRepo.findById(mi.getIngredientId())
                    .orElseThrow(() -> new EntityNotFoundException(
                            "Ingredient " + mi.getIngredientId()));
            BigDecimal share = nz(mi.getLinePriceShare());
            if (type == TemplateType.GROUP && !anyGroupPriceSet && i == 0) {
                share = nz(t.getLinePrice());
            }
            ComboLineTemplateMember m = ComboLineTemplateMember.builder()
                    .template(t)
                    .ingredient(ing)
                    .quantityPerPortion(nz(mi.getQuantityPerPortion(), BigDecimal.ONE))
                    .linePriceShare(share)
                    .displayOrder(mi.getDisplayOrder() != null ? mi.getDisplayOrder() : order++)
                    .invoiceNameOverride(type == TemplateType.POOL
                            ? mi.getInvoiceNameOverride() : null)
                    // Phase 6.1 — VAT per-member chỉ dùng cho POOL (default 8% nếu null).
                    .vatPercent(type == TemplateType.POOL
                            ? (mi.getVatPercent() != null ? mi.getVatPercent() : 8)
                            : null)
                    // Phase 7 — giá app (null = fallback về linePriceShare)
                    .linePriceShareShopee(mi.getLinePriceShareShopee())
                    .linePriceShareGrab(mi.getLinePriceShareGrab())
                    .linePriceShareXanhSm(mi.getLinePriceShareXanhSm())
                    .build();
            t.getMembers().add(m);
        }
    }

    private ComboLineTemplateResponse toResponse(ComboLineTemplate t, boolean inUse) {
        return ComboLineTemplateResponse.builder()
                .id(t.getId())
                .name(t.getName())
                .type(t.getType() != null ? t.getType() : TemplateType.SINGLE)
                .linePrice(t.getLinePrice())
                .vatPercent(t.getVatPercent())
                .groupQty(t.getGroupQty())
                .isActive(t.getIsActive())
                .inUse(inUse)
                .members(t.getMembers().stream().map(m -> ComboLineTemplateResponse.MemberOut.builder()
                        .id(m.getId())
                        .ingredientId(m.getIngredient().getId())
                        .ingredientName(m.getIngredient().getName())
                        .ingredientUnit(m.getIngredient().getUnit())
                        .quantityPerPortion(m.getQuantityPerPortion())
                        .linePriceShare(m.getLinePriceShare())
                        .displayOrder(m.getDisplayOrder())
                        .invoiceNameOverride(m.getInvoiceNameOverride())
                        .vatPercent(m.getVatPercent())
                        // Phase 7 — giá app
                        .linePriceShareShopee(m.getLinePriceShareShopee())
                        .linePriceShareGrab(m.getLinePriceShareGrab())
                        .linePriceShareXanhSm(m.getLinePriceShareXanhSm())
                        .build()).collect(Collectors.toList()))
                .build();
    }

    private static BigDecimal nz(BigDecimal v) { return v != null ? v : BigDecimal.ZERO; }
    private static BigDecimal nz(BigDecimal v, BigDecimal d) { return v != null ? v : d; }
}
