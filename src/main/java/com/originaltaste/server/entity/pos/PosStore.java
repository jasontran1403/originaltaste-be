package com.originaltaste.server.entity.pos;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;

@Entity
@Table(name = "pos_stores")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString
public class PosStore {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(length = 200)
    private String address;

    @Column(length = 20)
    private String phone;

    @Column(length = 500)
    private String avatarUrl;

    @Column(nullable = false)
    @Builder.Default
    private boolean active = true;

    @Column(name = "printer_ip", length = 50)
    private String printerIp;

    @Column(name = "shopee_rate", precision = 6, scale = 4)
    @Builder.Default
    private BigDecimal shopeeRate = new BigDecimal("0.3305");

    @Column(name = "grab_rate", precision = 6, scale = 4)
    @Builder.Default
    private BigDecimal grabRate = new BigDecimal("0.2904");

    /** Phí sàn Xanh SM Ngon — thêm 2026-11-28. */
    @Column(name = "xanh_sm_rate", precision = 6, scale = 4)
    @Builder.Default
    private BigDecimal xanhSmRate = new BigDecimal("0.2500");

    @Column(name = "referral_rate", precision = 5, scale = 4)
    @Builder.Default
    private BigDecimal referralRate = new BigDecimal("0.05");

    /**
     * Phase 6.2 (Fix #4) — Passcode của store để xóa đơn / verify menu PIN.
     * - Admin cấu hình qua màn "Thông tin Store" (AdminController PUT /store/info).
     * - POS verify khi user bấm xóa đơn / mở menu khóa.
     * - 6 chữ số. null = chưa đặt → BE từ chối mọi request cần passcode.
     */
    @Column(name = "pos_passcode", length = 10)
    private String posPasscode;

    /**
     * Tỷ lệ phí sàn theo platform. Trả BigDecimal.ZERO khi chưa cấu hình
     * hoặc không phải đơn sàn — gọi chỗ nào cũng khỏi lo null.
     */
    public BigDecimal platformRate(com.originaltaste.server.enumtype.AppPlatform platform) {
        if (platform == null) return BigDecimal.ZERO;
        BigDecimal r = switch (platform) {
            case SHOPEE_FOOD -> shopeeRate;
            case GRAB_FOOD   -> grabRate;
            case XANH_SM     -> xanhSmRate;
        };
        return r != null ? r : BigDecimal.ZERO;
    }
}
