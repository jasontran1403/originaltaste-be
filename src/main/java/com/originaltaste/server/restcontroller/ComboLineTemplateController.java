package com.originaltaste.server.restcontroller;

import com.originaltaste.server.dto.pos.ComboLineTemplateResponse;
import com.originaltaste.server.dto.pos.CreateComboLineTemplateRequest;
import com.originaltaste.server.dto.response.ApiResponse;
import com.originaltaste.server.entity.User;
import com.originaltaste.server.entity.pos.TemplateType;
import com.originaltaste.server.repository.pos.PosUserStoreRepository;
import com.originaltaste.server.service.ComboLineTemplateService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Quản lý mẫu dòng hóa đơn combo (Phase 6 + 6.1 + per-store scoping).
 * - Scope theo storeId của user hiện tại: mỗi store chỉ nhìn thấy template của mình.
 * - Query ?type=SINGLE|GROUP|POOL để lọc theo loại.
 */
@RestController
@RequestMapping("/api/pos/combo-line-templates")
@RequiredArgsConstructor
public class ComboLineTemplateController {

    private final ComboLineTemplateService service;
    private final PosUserStoreRepository posUserStoreRepository;

    @GetMapping
    public ResponseEntity<ApiResponse<List<ComboLineTemplateResponse>>> list(
            @RequestParam(defaultValue = "false") boolean includeInactive,
            @RequestParam(required = false) TemplateType type,
            Authentication auth) {
        try {
            Long storeId = extractStoreId(auth);
            return ResponseEntity.ok(ApiResponse.success(
                    service.list(includeInactive, type, storeId), "OK"));
        } catch (Exception e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<ComboLineTemplateResponse>> get(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(ApiResponse.success(service.get(id), "OK"));
        } catch (Exception e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    @PostMapping
    public ResponseEntity<ApiResponse<ComboLineTemplateResponse>> create(
            @RequestBody CreateComboLineTemplateRequest req,
            Authentication auth) {
        try {
            Long storeId = extractStoreId(auth);
            return ResponseEntity.ok(ApiResponse.success(
                    service.create(req, storeId), "Tạo template thành công"));
        } catch (Exception e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<ComboLineTemplateResponse>> update(
            @PathVariable Long id,
            @RequestBody CreateComboLineTemplateRequest req) {
        try {
            return ResponseEntity.ok(ApiResponse.success(
                    service.update(id, req), "Cập nhật template thành công"));
        } catch (Exception e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    /**
     * Phase 6.1 — Batch tạo SINGLE template cho tất cả NL active của STORE hiện tại.
     * Chạy 1 lần để migrate dữ liệu cũ. Idempotent (chỉ tạo cho NL chưa có).
     */
    @PostMapping("/migrate/auto-create-singles")
    public ResponseEntity<ApiResponse<java.util.Map<String, Integer>>> migrateSingles(
            Authentication auth) {
        try {
            Long storeId = extractStoreId(auth);
            return ResponseEntity.ok(ApiResponse.success(
                    service.batchAutoCreateSinglesForAllIngredients(storeId),
                    "Migrate hoàn tất"));
        } catch (Exception e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    /**
     * Phase 6.1 — Thêm 1 ingredient vào template có sẵn (POOL/GROUP).
     * Cho phép cả khi inUse (chỉ add, không sửa member cũ).
     */
    @PostMapping("/{id}/members")
    public ResponseEntity<ApiResponse<ComboLineTemplateResponse>> addMember(
            @PathVariable Long id,
            @RequestBody CreateComboLineTemplateRequest.MemberInput member) {
        try {
            return ResponseEntity.ok(ApiResponse.success(
                    service.addMember(id, member), "Đã thêm NL vào template"));
        } catch (Exception e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable Long id) {
        try {
            service.delete(id);
            return ResponseEntity.ok(ApiResponse.success(null, "Xóa thành công"));
        } catch (Exception e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    // ─── Helpers ───────────────────────────────────────────────────────────

    /** Lấy storeId của user hiện tại từ Authentication (y hệt PosController). */
    private Long extractStoreId(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) {
            throw new RuntimeException("Chưa xác thực.");
        }
        User user = (User) auth.getPrincipal();
        return posUserStoreRepository.findByUserId(user.getId())
                .orElseThrow(() -> new RuntimeException(
                        "Tài khoản chưa được gán vào store nào. Vui lòng liên hệ admin."))
                .getStore().getId();
    }
}
