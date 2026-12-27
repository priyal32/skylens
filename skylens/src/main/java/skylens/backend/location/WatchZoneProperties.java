package skylens.backend.location;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "skylens.location")
public record WatchZoneProperties(
        double latitude,
        double longitude,
        double radiusKm
) {
}
