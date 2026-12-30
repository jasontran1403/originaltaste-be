package com.originaltaste.server.einvoice.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * Map 1 cửa hàng / địa điểm kinh doanh ↔ 1 ký hiệu hóa đơn trên Viettel.
 *
 * Mỗi row = 1 dải hóa đơn đã được đăng ký bên vinvoice.viettel.vn (vào
 * "Cập nhật ký hiệu hóa đơn" trên web vinvoice), trong đó:
 *   - templateCode  + invoiceSeries  : mẫu/ký hiệu — identify dải
 *   - shopCode / shopName            : "Mã cửa hàng" / "Tên cửa hàng" trên form
 *   - businessLocationCode/Name/Addr : "Mã/Tên/Địa chỉ địa điểm kinh doanh"
 *                                      (chuỗi 5 ký tự, tra tại dichvucong.gdt.gov.vn)
 *
 * Vì user đã bind ký hiệu ↔ địa điểm trên web, khi phát hành chỉ cần gửi
 * đúng `invoiceSeries`, Viettel tự lấy info địa điểm từ web config.
 * businessLocation* ở đây cache lại để UI/log hiển thị cho đẹp, và để
 * BE có thể gửi kèm qua API (optional, Viettel ưu tiên dữ liệu API hơn web).
 */
@Entity
@Table(name = "einvoice_store",
        uniqueConstraints = @UniqueConstraint(columnNames = {"invoice_series"}))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class EInvoiceStore {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Mẫu hóa đơn, vd "1/002". */
    @Column(name = "template_code", nullable = false, length = 20)
    private String templateCode;

    /** Ký hiệu hóa đơn, vd "C26MOA". Unique vì mỗi dải 1 row. */
    @Column(name = "invoice_series", nullable = false, length = 20)
    private String invoiceSeries;

    /** Mã cửa hàng (hiển thị trên form "Cập nhật ký hiệu HĐ" của Viettel). */
    @Column(name = "shop_code", length = 50)
    private String shopCode;

    /** Tên cửa hàng. */
    @Column(name = "shop_name", length = 400)
    private String shopName;

    /** Mã địa điểm KD — chuỗi 5 ký tự theo CQT. */
    @Column(name = "business_location_code", length = 5)
    private String businessLocationCode;

    /** Tên địa điểm KD. */
    @Column(name = "business_location_name", length = 400)
    private String businessLocationName;

    /** Địa chỉ địa điểm KD. */
    @Column(name = "business_location_address", length = 500)
    private String businessLocationAddress;

    /** Ghi chú nội bộ (optional). */
    @Column(length = 500)
    private String note;

    @Column(nullable = false)
    @Builder.Default
    private boolean active = true;

    @Column(name = "display_order", nullable = false)
    @Builder.Default
    private int displayOrder = 0;
}