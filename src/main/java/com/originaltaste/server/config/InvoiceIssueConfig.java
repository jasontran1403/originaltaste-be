// src/main/java/com/originaltaste/server/config/InvoiceIssueConfig.java
package com.originaltaste.server.config;

import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties(prefix = "invoice.issue")
@Getter
public class InvoiceIssueConfig {

    private long poolGapMillis = 90_000L;

    private boolean saleDraftOnly = true;

    private boolean posAutoIssue = true;

    /**
     * 2026-12-29 — Độ trễ TỐI THIỂU kể từ lúc enqueue (user bấm Sync HĐ) đến
     * lúc được lấy ra phát hành. Default 15 phút. User có thể chỉnh trong
     * application.yml (invoice.issue.initial-delay-millis).
     */
    private long initialDelayMillis = 15L * 60L * 1000L;

    /**
     * 2026-12-29 — Chu kỳ scheduler poll bảng invoice_issue_task để tìm job
     * eligible. Default 10 giây.
     */
    private long pollIntervalMillis = 10_000L;

    public void setPoolGapMillis(long v) { this.poolGapMillis = v; }
    public void setSaleDraftOnly(boolean v) { this.saleDraftOnly = v; }
    public void setPosAutoIssue(boolean v) { this.posAutoIssue = v; }
    public void setInitialDelayMillis(long v) { this.initialDelayMillis = v; }
    public void setPollIntervalMillis(long v) { this.pollIntervalMillis = v; }
}
