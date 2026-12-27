package skylens.backend.storage;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.Assert;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.s3.S3Client;

@Configuration
@EnableConfigurationProperties(StorageProperties.class)
@ConditionalOnProperty(prefix = "skylens.storage", name = "enabled", havingValue = "true")
public class AwsStorageConfig {

    @Bean
    DynamoDbClient dynamoDbClient(StorageProperties properties) {
        Assert.hasText(properties.region(), "skylens.storage.region must be configured when storage is enabled");
        return DynamoDbClient.builder()
                .region(Region.of(properties.region()))
                .build();
    }

    @Bean
    S3Client s3Client(StorageProperties properties) {
        Assert.hasText(properties.region(), "skylens.storage.region must be configured when storage is enabled");
        return S3Client.builder()
                .region(Region.of(properties.region()))
                .build();
    }
}
