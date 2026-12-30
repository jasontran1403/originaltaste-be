package com.originaltaste.server.service;

import com.originaltaste.server.dto.request.ManualImportRequest;
import com.originaltaste.server.dto.response.ManualImportResponse;
import com.originaltaste.server.entity.User;

public interface ManualImportService {
    ManualImportResponse importBatch(ManualImportRequest request, User actor);
}