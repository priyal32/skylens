package skylens.backend.insights;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.Assert;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

@Configuration
@EnableConfigurationProperties(InsightsProperties.class)
@ConditionalOnProperty(prefix = "skylens.insights", name = "enabled", havingValue = "true")
public class InsightsConfig {

    @Bean
    @ConditionalOnMissingBean(DynamoDbClient.class)
    DynamoDbClient insightsDynamoDbClient(InsightsProperties properties) {
        Assert.hasText(properties.region(), "skylens.insights.region must be configured when insights are enabled");
        return DynamoDbClient.builder().region(Region.of(properties.region())).build();
    }
}
