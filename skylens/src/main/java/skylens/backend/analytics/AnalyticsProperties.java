package skylens.backend.analytics;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "skylens.analytics")
public record AnalyticsProperties(
        boolean enabled,
        String tableName,
        int highTrafficThreshold,
        long retentionSeconds,
        String kafkaGroupId,
        String region,
        String eventBusName
) {
}
