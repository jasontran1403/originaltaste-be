package com.originaltaste.server.config;

import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Hằng số cho flow "cầu nối xuất hóa đơn":
 *   Tài khoản 447hvb (user id 3, store id 6) tạo đơn có yêu cầu xuất hóa đơn
 *   → copy 1 bản sang ot-447hvb (user id 16, store id 9) để phát hành hóa đơn.
 *
 * Sau này nếu ot-447hvb tự hoạt động → chỉnh cấu hình này.
 *
 * 2026-11-28 — SỬA LỖI "đơn tự nhảy sang store copy":
 *   Trước đây PosService.createOrder() copy đơn NGAY khi client gửi
 *   requestInvoice = true, KHÔNG kiểm tra đơn có thuộc store nguồn hay không.
 *   Hệ quả: bất kỳ cửa hàng nào bấm "Có" ở hộp thoại "Xuất hóa đơn?" lúc thanh
 *   toán cũng đẩy một bản copy vào store 9, nhân viên tưởng hệ thống tự đồng bộ.
 *   Nay:
 *     • copyOnCreate = false  → tạo đơn KHÔNG bao giờ tự copy; chỉ nút
 *       "Sync HĐ" ở màn Lịch sử mới sinh bản copy.
 *     • Dù bật lại copyOnCreate, đơn vẫn phải thuộc đúng sourceStoreId.
 */
@Getter
@Configuration
@ConfigurationProperties(prefix = "pos.invoice-copy")
public class PosInvoiceCopyConfig {

    /** Có bật cơ chế copy không. */
    private boolean enabled = true;

    /**
     * Có tự copy đơn ngay lúc tạo đơn (khi client gửi requestInvoice = true) hay không.
     * MẶC ĐỊNH FALSE — chỉ đồng bộ khi user bấm "Sync HĐ" ở màn Lịch sử.
     */
    private boolean copyOnCreate = false;

    /** User id của tài khoản gốc (447hvb). */
    private long sourceUserId = 3L;

    /** Store id gốc (447HVB). */
    private long sourceStoreId = 6L;

    /** User id của tài khoản nhận copy (ot-447hvb). */
    private long targetUserId = 16L;

    /** Store id nhận copy (OT-447HVB). */
    private long targetStoreId = 9L;

    /** Tên nhân viên hiển thị khi auto-open ca của target. */
    private String targetShiftStaffName = "AUTO-INVOICE-BRIDGE";

    /** Dải hóa đơn (invoice series) của store nhận copy — chèn vào mã đơn copy. */
    private String targetInvoiceSeries = "C27MOA";

    private long autoIssueQuietMillis = 3000L;

    private long autoIssueMaxWaitMillis = 15000L;

    /** Đơn của store này có được phép đồng bộ sang store hóa đơn không. */
    public boolean isSourceStore(Long storeId) {
        return storeId != null && storeId == sourceStoreId;
    }

    // Setters cho ConfigurationProperties binding
    public void setEnabled(boolean v) { this.enabled = v; }
    public void setCopyOnCreate(boolean v) { this.copyOnCreate = v; }
    public void setSourceUserId(long v) { this.sourceUserId = v; }
    public void setSourceStoreId(long v) { this.sourceStoreId = v; }
    public void setTargetUserId(long v) { this.targetUserId = v; }
    public void setTargetStoreId(long v) { this.targetStoreId = v; }
    public void setTargetShiftStaffName(String v) { this.targetShiftStaffName = v; }
    public void setTargetInvoiceSeries(String v) { this.targetInvoiceSeries = v; }
    public void setAutoIssueQuietMillis(long v) { this.autoIssueQuietMillis = v; }
    public void setAutoIssueMaxWaitMillis(long v) { this.autoIssueMaxWaitMillis = v; }
}