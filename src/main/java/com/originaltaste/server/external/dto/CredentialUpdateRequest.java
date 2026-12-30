package com.originaltaste.server.external.dto;

import lombok.Data;

/**
 * Body cập nhật credential 1 sàn.
 * - Cập nhật cookie hằng ngày: chỉ cần {@code cookie}.
 * - Khai báo auto-login (tùy chọn): {@code username, password, loginUrl}.
 */
@Data
public class CredentialUpdateRequest {
    private String cookie;
    private String username;
    private String password;
    private String loginUrl;
}
