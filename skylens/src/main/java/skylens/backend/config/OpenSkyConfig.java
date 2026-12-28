package skylens.backend.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

@Configuration
@EnableConfigurationProperties(OpenSkyProperties.class)
public class OpenSkyConfig {

    @Bean
    RestClient openSkyRestClient(OpenSkyProperties properties) {
        RestClient.Builder builder = RestClient.builder().baseUrl(properties.baseUrl());
        // Optional basic auth — set opensky.username and opensky.password to unlock
        // the authenticated API tier (higher rate limits, more flight fields).
        if (hasText(properties.username()) && hasText(properties.password())) {
            String credentials = properties.username().trim() + ":" + properties.password().trim();
            String encoded = Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
            builder.defaultHeader("Authorization", "Basic " + encoded);
        }
        return builder.build();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
