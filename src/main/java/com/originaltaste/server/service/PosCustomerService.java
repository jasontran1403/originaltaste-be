// service/PosCustomerService.java
package com.originaltaste.server.service;

import com.originaltaste.server.entity.pos.PosCustomer;
import com.originaltaste.server.enumtype.PosCustomerType;
import com.originaltaste.server.repository.pos.PosCustomerRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class PosCustomerService {

    private final PosCustomerRepository repo;

    // ── Chuẩn hoá SĐT → 0xxxxxxxxx ──────────────────────────────
    // Hỗ trợ: +84913643618, 84913643618, 913643618, 0913643618
    public static String normalizePhone(String raw) {
        if (raw == null) return null;
        String s = raw.replaceAll("[\\s\\-]", "");   // xóa space + dash
        if (s.startsWith("+84")) s = "0" + s.substring(3);
        else if (s.startsWith("84") && s.length() == 11) s = "0" + s.substring(2);
        else if (!s.startsWith("0") && s.length() == 9)  s = "0" + s;
        return s;
    }

    public List<PosCustomer> search(String rawPhone) {
        String normalized = normalizePhone(rawPhone);
        if (normalized == null || normalized.isBlank()) return List.of();
        return repo.findByPhoneContaining(normalized);
    }

    public Optional<PosCustomer> findByPhone(String rawPhone) {
        String normalized = normalizePhone(rawPhone);
        if (normalized == null) return Optional.empty();
        return repo.findByPhone(normalized);
    }

    /**
     * Tạo mới hoặc cập nhật khách hàng.
     * - Nếu đã tồn tại theo phone → cập nhật name + các fields nếu có giá trị mới
     * - Nếu chưa có → tạo mới
     * - referredByPhone: tìm khách hàng theo SĐT → lấy id, name, phone snapshot
     *   Nếu không tìm thấy → bỏ qua, không báo lỗi
     *   Nếu đã có referrer → không ghi đè
     */
    public PosCustomer createOrUpdate(
            String rawPhone,
            String name,
            long   storeId,
            String dateOfBirth,       // nullable
            String deliveryAddress,   // nullable
            String rawReferredByPhone, // nullable
            String customerType,
            // Phase #34 — thông tin công ty (nullable all). taxCode non-blank
            // sẽ bật flow xuất HĐ GTGT cho khách này ở PosService.createOrder.
            String companyName,
            String taxCode,
            String companyAddress,
            // Phase #45 — email nhận HĐ (nhiều email, ";"-separated). Cùng semantic
            // null=giữ nguyên / blank=clear / value=set như company fields.
            String invoiceEmails
    ) {
        String phone = normalizePhone(rawPhone);

        // Resolve người giới thiệu
        Long   referredById    = null;
        String referredByName  = null;
        String referredByPhone = null;

        if (rawReferredByPhone != null && !rawReferredByPhone.isBlank()) {
            String refPhone = normalizePhone(rawReferredByPhone);
            // Không thể tự giới thiệu chính mình
            if (!refPhone.equals(phone)) {
                Optional<PosCustomer> referrer = repo.findByPhone(refPhone);
                if (referrer.isPresent()) {
                    referredById    = referrer.get().getId();
                    referredByName  = referrer.get().getName();
                    referredByPhone = referrer.get().getPhone();
                }
                // Không tìm thấy → bỏ qua, không set
            }
        }

        // Phase #10 — MST KHÔNG được trùng trong cùng 1 pos_store. So khớp nguyên
        // chuỗi (cho phép "-" ở chi nhánh, vd "0302093917-001" khác mẹ
        // "0302093917"). Bỏ qua chính khách đang cập nhật (cùng phone).
        if (taxCode != null && !taxCode.isBlank()) {
            String tc = taxCode.trim();
            for (PosCustomer other : repo.findByStoreIdAndTaxCode(storeId, tc)) {
                if (!normalizePhone(other.getPhone()).equals(phone)) {
                    throw new IllegalArgumentException(
                            "Mã số thuế \"" + tc + "\" đã được dùng bởi khách "
                                    + other.getName() + " (" + other.getPhone()
                                    + ") trong cửa hàng này.");
                }
            }
        }

        PosCustomerType type = PosCustomerType.KLE;
        if (customerType != null && !customerType.isBlank()) {
            try { type = PosCustomerType.valueOf(customerType.trim()); }
            catch (IllegalArgumentException ignored) {}
        }
        final PosCustomerType finalType = type;


        final Long   finalRefId    = referredById;
        final String finalRefName  = referredByName;
        final String finalRefPhone = referredByPhone;

        // Phase #34 — semantic 3 field company:
        //   null         → KHÔNG đụng (giữ nguyên giá trị DB hiện tại)
        //   ""  / blank  → CLEAR (set null)
        //   có giá trị   → SET to trimmed value
        // Cho phép controller cũ (7-args) truyền null mà không xóa info đã lưu.

        return repo.findByPhone(phone)
                .map(c -> {
                    // Cập nhật name
                    c.setName(name.trim());
                    c.setCustomerType(finalType);
                    // Cập nhật optional fields nếu có giá trị
                    if (dateOfBirth != null && !dateOfBirth.isBlank())
                        c.setDateOfBirth(dateOfBirth.trim());
                    if (deliveryAddress != null && !deliveryAddress.isBlank())
                        c.setDeliveryAddress(deliveryAddress.trim());

                    // Phase #34 — apply semantic null=unchanged / blank=clear / value=set
                    applyCompanyField(companyName,    c::setCompanyName);
                    applyCompanyField(taxCode,        c::setTaxCode);
                    applyCompanyField(companyAddress, c::setCompanyAddress);
                    // Phase #45 — email nhận HĐ
                    applyCompanyField(invoiceEmails,  c::setInvoiceEmails);

                    // Chỉ set referrer nếu chưa có (không cho đổi người giới thiệu)
                    if (c.getReferredByCustomerId() == null && finalRefId != null) {
                        c.setReferredByCustomerId(finalRefId);
                        c.setReferredByName(finalRefName);
                        c.setReferredByPhone(finalRefPhone);
                    }

                    return repo.save(c);
                })
                .orElseGet(() -> repo.save(
                        PosCustomer.builder()
                                .phone(phone)
                                .storeId(storeId)
                                .name(name.trim())
                                .customerType(finalType)
                                .dateOfBirth(
                                        dateOfBirth != null && !dateOfBirth.isBlank()
                                                ? dateOfBirth.trim() : null)
                                .deliveryAddress(
                                        deliveryAddress != null && !deliveryAddress.isBlank()
                                                ? deliveryAddress.trim() : null)
                                .referredByCustomerId(finalRefId)
                                .referredByName(finalRefName)
                                .referredByPhone(finalRefPhone)
                                // Phase #34 — 3 field công ty (new customer: blank/null → null)
                                .companyName(
                                        companyName != null && !companyName.isBlank()
                                                ? companyName.trim() : null)
                                .taxCode(
                                        taxCode != null && !taxCode.isBlank()
                                                ? taxCode.trim() : null)
                                .companyAddress(
                                        companyAddress != null && !companyAddress.isBlank()
                                                ? companyAddress.trim() : null)
                                // Phase #45 — email nhận HĐ (new customer: blank/null → null)
                                .invoiceEmails(
                                        invoiceEmails != null && !invoiceEmails.isBlank()
                                                ? invoiceEmails.trim() : null)
                                .build()));
    }

    /**
     * Phase #34 helper — apply 1 field company theo semantic:
     *   input == null       → bỏ qua (giữ nguyên DB)
     *   input blank / empty → clear (set null)
     *   input có giá trị    → set trimmed value
     */
    private static void applyCompanyField(String input,
                                          java.util.function.Consumer<String> setter) {
        if (input == null) return;  // không đụng
        String trimmed = input.trim();
        setter.accept(trimmed.isEmpty() ? null : trimmed);
    }

    public PosCustomer createOrUpdate(String rawPhone, String name, long storeId) {
        return createOrUpdate(rawPhone, name, storeId, null, null, null, null,
                null, null, null, null);  // Phase #34 company + Phase #45 email = null
    }

    /**
     * Phase #34 — Overload 7-args BACKWARD COMPAT cho các controller cũ
     * (AdminController, SuperAdminController) chưa pass 3 field company.
     * Delegate về 10-args với company fields = null (không đụng gì đến info
     * công ty hiện có — chỉ update các field cơ bản).
     */
    public PosCustomer createOrUpdate(
            String rawPhone,
            String name,
            long   storeId,
            String dateOfBirth,
            String deliveryAddress,
            String rawReferredByPhone,
            String customerType
    ) {
        return createOrUpdate(rawPhone, name, storeId,
                dateOfBirth, deliveryAddress, rawReferredByPhone, customerType,
                null, null, null, null);  // Phase #34 company + Phase #45 email = null
    }
}