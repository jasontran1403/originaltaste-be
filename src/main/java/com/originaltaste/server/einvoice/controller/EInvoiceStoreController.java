package com.originaltaste.server.einvoice.controller;

import com.originaltaste.server.dto.response.ApiResponse;
import com.originaltaste.server.einvoice.entity.EInvoiceStore;
import com.originaltaste.server.einvoice.repository.EInvoiceStoreRepository;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * CRUD cho bảng einvoice_store — bảng mapping cửa hàng ↔ dải hóa đơn Viettel.
 *
 * Dùng khi account có nhiều cửa hàng dùng chung 1 tài khoản Viettel nhưng
 * mỗi cửa hàng 1 ký hiệu hóa đơn riêng (vd C26MOA, C26MOB). UI phát hành
 * fetch list rồi chỉ cần chọn 1 row — BE tự override invoiceSeries/
 * templateCode theo row đó.
 *
 * ACCOUNTANT / SUPERADMIN mới được phép sửa.
 */
@RestController
@RequestMapping("/api/pos/einvoice/business-locations")
@RequiredArgsConstructor
@Log4j2
public class EInvoiceStoreController {

    private final EInvoiceStoreRepository repo;

    /**
     * GET — list tất cả cửa hàng.
     *   ?activeOnly=true → chỉ cửa hàng đang hoạt động (default UI phát hành)
     *   ?activeOnly=false → cả inactive (cho màn CRUD của accountant)
     */
    @GetMapping
    public ResponseEntity<ApiResponse<List<EInvoiceStore>>> list(
            @RequestParam(defaultValue = "true") boolean activeOnly) {
        List<EInvoiceStore> data = activeOnly
                ? repo.findAllByActiveTrueOrderByDisplayOrderAscIdAsc()
                : repo.findAllByOrderByDisplayOrderAscIdAsc();
        return ResponseEntity.ok(ApiResponse.success(data, "OK"));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<EInvoiceStore>> get(@PathVariable Long id) {
        return repo.findById(id)
                .map(s -> ResponseEntity.ok(ApiResponse.success(s, "OK")))
                .orElse(ResponseEntity.ok(ApiResponse.error(404, "Không tìm thấy cửa hàng #" + id)));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<EInvoiceStore>> create(@RequestBody StoreForm form) {
        try {
            validate(form, null);
            EInvoiceStore saved = repo.save(form.toEntity(new EInvoiceStore()));
            log.info("[EInvoiceStore] Tạo #{} series={}", saved.getId(), saved.getInvoiceSeries());
            return ResponseEntity.ok(ApiResponse.success(saved, "Đã tạo"));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<EInvoiceStore>> update(@PathVariable Long id,
                                                             @RequestBody StoreForm form) {
        return repo.findById(id).map(existing -> {
            try {
                validate(form, id);
                EInvoiceStore saved = repo.save(form.toEntity(existing));
                log.info("[EInvoiceStore] Cập nhật #{} series={}", id, saved.getInvoiceSeries());
                return ResponseEntity.ok(ApiResponse.success(saved, "Đã cập nhật"));
            } catch (IllegalArgumentException e) {
                return ResponseEntity.ok(ApiResponse.<EInvoiceStore>error(400, e.getMessage()));
            }
        }).orElse(ResponseEntity.ok(ApiResponse.error(404, "Không tìm thấy #" + id)));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable Long id) {
        if (!repo.existsById(id)) {
            return ResponseEntity.ok(ApiResponse.error(404, "Không tìm thấy #" + id));
        }
        repo.deleteById(id);
        log.info("[EInvoiceStore] Xóa #{}", id);
        return ResponseEntity.ok(ApiResponse.success(null, "Đã xóa"));
    }

    /** Validate business rules. id=null khi tạo mới, có id khi sửa (bỏ qua chính mình). */
    private void validate(StoreForm f, Long id) {
        if (f == null) throw new IllegalArgumentException("Thiếu dữ liệu");
        if (isBlank(f.templateCode))  throw new IllegalArgumentException("Mẫu hóa đơn bắt buộc");
        if (isBlank(f.invoiceSeries)) throw new IllegalArgumentException("Ký hiệu hóa đơn bắt buộc");

        // Theo Nghị định 68: truyền businessLocation* thì phải đủ cả 3
        boolean anyBl = !isBlank(f.businessLocationCode) || !isBlank(f.businessLocationName)
                || !isBlank(f.businessLocationAddress);
        if (anyBl) {
            if (isBlank(f.businessLocationCode))
                throw new IllegalArgumentException("Thiếu mã địa điểm kinh doanh");
            if (f.businessLocationCode.trim().length() > 5)
                throw new IllegalArgumentException("Mã địa điểm kinh doanh tối đa 5 ký tự");
            if (isBlank(f.businessLocationName))
                throw new IllegalArgumentException("Thiếu tên địa điểm kinh doanh");
            if (isBlank(f.businessLocationAddress))
                throw new IllegalArgumentException("Thiếu địa chỉ địa điểm kinh doanh");
        }

        repo.findByInvoiceSeries(f.invoiceSeries.trim()).ifPresent(existing -> {
            if (id == null || !existing.getId().equals(id)) {
                throw new IllegalArgumentException(
                        "Ký hiệu hóa đơn \"" + f.invoiceSeries + "\" đã tồn tại");
            }
        });
    }

    private static boolean isBlank(String s) { return s == null || s.isBlank(); }

    /** Form body cho create/update — dùng chung. */
    @Data
    public static class StoreForm {
        private String templateCode;
        private String invoiceSeries;
        private String shopCode;
        private String shopName;
        private String businessLocationCode;
        private String businessLocationName;
        private String businessLocationAddress;
        private String note;
        private Boolean active;
        private Integer displayOrder;

        /** Áp form lên entity (tạo mới hoặc cập nhật in-place). */
        public EInvoiceStore toEntity(EInvoiceStore e) {
            e.setTemplateCode(trim(templateCode));
            e.setInvoiceSeries(trim(invoiceSeries));
            e.setShopCode(trim(shopCode));
            e.setShopName(trim(shopName));
            e.setBusinessLocationCode(trim(businessLocationCode));
            e.setBusinessLocationName(trim(businessLocationName));
            e.setBusinessLocationAddress(trim(businessLocationAddress));
            e.setNote(trim(note));
            if (active != null) e.setActive(active);
            if (displayOrder != null) e.setDisplayOrder(displayOrder);
            return e;
        }

        private static String trim(String s) { return s == null ? null : s.trim(); }
    }
}