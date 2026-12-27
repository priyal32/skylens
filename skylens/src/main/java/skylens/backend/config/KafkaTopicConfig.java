package skylens.backend.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
@ConditionalOnProperty(prefix = "skylens.kafka", name = "auto-create-topics", havingValue = "true")
public class KafkaTopicConfig {

    @Bean
    NewTopic flightUpdatesTopic(
            @Value("${skylens.kafka.flight-updates-topic}") String topicName,
            @Value("${skylens.kafka.max-message-bytes}") int maxMessageBytes
    ) {
        return TopicBuilder.name(topicName)
                .partitions(1)
                .replicas(1)
                .config("max.message.bytes", String.valueOf(maxMessageBytes))
                .build();
    }
}
