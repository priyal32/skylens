package skylens.backend.storage;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "skylens.storage")
public record StorageProperties(
        boolean enabled,
        String region,
        String latestFlightsTable,
        String archiveBucket,
        long latestFlightTtlSeconds,
        String kafkaGroupId
) {
}
