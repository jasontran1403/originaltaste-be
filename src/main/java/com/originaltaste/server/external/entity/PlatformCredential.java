package com.originaltaste.server.external.entity;

import com.originaltaste.server.enumtype.AppPlatform;
import jakarta.persistence.*;
import lombok.*;

/**
 * Thông tin đăng nhập / phiên làm việc với sàn (Grab, Shopee) để fetch đơn.
 *
 * Mỗi sàn 1 dòng (platform UNIQUE).
 *
 * - cookie          : chuỗi Cookie hiện tại (chứa JWT mexusers_authn_token…).
 *                     Admin dán tay mỗi ngày HOẶC auto-login sinh ra.
 * - tokenExpiresAt  : epoch millis — hạn JWT, decode từ cookie để biết khi nào hết hạn.
 * - username/password/loginUrl : dùng cho auto-login (khi cookie hết hạn).
 *                     Chỉ chạy được khi đã biết chính xác request login của sàn.
 */
@Entity
@Table(name = "platform_credential",
        uniqueConstraints = @UniqueConstraint(columnNames = "platform"))
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class PlatformCredential {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(name = "platform", nullable = false, length = 20)
    private AppPlatform platform;

    /** Chuỗi Cookie đầy đủ gửi kèm header khi gọi API sàn. */
    @Column(name = "cookie", columnDefinition = "LONGTEXT")
    private String cookie;

    /** Hạn JWT trong cookie (epoch millis). null = chưa decode được. */
    @Column(name = "token_expires_at")
    private Long tokenExpiresAt;

    // ── Auto-login (tùy chọn) ─────────────────────────────────────
    @Column(name = "username", length = 200)
    private String username;

    @Column(name = "password", length = 200)
    private String password;

    @Column(name = "login_url", length = 500)
    private String loginUrl;

    @Column(name = "enabled", nullable = false)
    @Builder.Default
    private Boolean enabled = true;

    @Column(name = "updated_at")
    private Long updatedAt;

    @PrePersist @PreUpdate
    void touch() {
        this.updatedAt = System.currentTimeMillis();
    }
}
