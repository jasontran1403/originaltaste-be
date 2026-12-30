package com.originaltaste.server.service;

import com.originaltaste.server.dto.request.AuthLoginRequest;
import com.originaltaste.server.dto.request.AuthRegisterRequest;
import com.originaltaste.server.dto.response.AuthResponse;

public interface AuthService {
    void register(AuthRegisterRequest request) throws Exception;
    AuthResponse login(AuthLoginRequest request) throws Exception;
}