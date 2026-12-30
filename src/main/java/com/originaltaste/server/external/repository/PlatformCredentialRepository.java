package com.originaltaste.server.external.repository;

import com.originaltaste.server.enumtype.AppPlatform;
import com.originaltaste.server.external.entity.PlatformCredential;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface PlatformCredentialRepository extends JpaRepository<PlatformCredential, Long> {
    Optional<PlatformCredential> findByPlatform(AppPlatform platform);
}
