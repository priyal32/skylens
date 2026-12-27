package skylens.backend.insights;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "skylens.insights")
public record InsightsProperties(boolean enabled, String region, String resultsTable) {
}
