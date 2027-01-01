package com.railsecure.common;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "railsecure")
public record RailSecureProperties(
        Demo demo,
        String issuer,
        String audience,
        String operatorName,
        String disclaimer,
        String keysDir,
        String pdfStorageDir,
        String adapterApiKey,
        String replicaId,
        List<String> allowedOrigins,
        int bundleTtlMinutes,
        int clockSkewSeconds,
        Sync sync,
        Outbox outbox,
        RateLimit rateLimit
) {
    public record Demo(boolean enabled) {}
    public record Sync(int maxBatchSize, int maxPayloadBytes) {}
    public record Outbox(long pollIntervalMs, int maxAttempts, boolean enabled) {}
    public record RateLimit(boolean enabled, int verifyPerMinute, int issuePerMinute, int syncPerMinute, int authPerMinute) {}
}
