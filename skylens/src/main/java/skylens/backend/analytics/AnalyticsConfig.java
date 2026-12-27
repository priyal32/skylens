package skylens.backend.analytics;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.Assert;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.eventbridge.EventBridgeClient;

@Configuration
@EnableConfigurationProperties(AnalyticsProperties.class)
@ConditionalOnProperty(prefix = "skylens.analytics", name = "enabled", havingValue = "true")
public class AnalyticsConfig {

    @Bean
    @ConditionalOnMissingBean(DynamoDbClient.class)
    DynamoDbClient analyticsDynamoDbClient(AnalyticsProperties properties) {
        Assert.hasText(properties.region(), "skylens.analytics.region must be configured when analytics is enabled");
        return DynamoDbClient.builder()
                .region(Region.of(properties.region()))
                .build();
    }

    @Bean
    EventBridgeClient eventBridgeClient(AnalyticsProperties properties) {
        Assert.hasText(properties.region(), "skylens.analytics.region must be configured when analytics is enabled");
        return EventBridgeClient.builder().region(Region.of(properties.region())).build();
    }
}
