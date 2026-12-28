package skylens.backend.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;

import java.time.Duration;
import java.util.Map;

/**
 * Optional Redis cache configuration.
 * Activate with: SKYLENS_REDIS_ENABLED=true (or skylens.redis.enabled=true)
 *
 * Cache names and their TTLs:
 *   flight-routes     — 30 min  (callsign → route details from ADSB.im)
 *   consumer-status   — 10 sec  (latest consumer counters for the status endpoint)
 */
@Configuration
@EnableCaching
@ConditionalOnProperty(name = "skylens.redis.enabled", havingValue = "true")
public class RedisConfig {

    @Bean
    public CacheManager cacheManager(RedisConnectionFactory connectionFactory) {
        GenericJackson2JsonRedisSerializer jsonSerializer = new GenericJackson2JsonRedisSerializer();

        RedisCacheConfiguration defaults = RedisCacheConfiguration.defaultCacheConfig()
                .serializeValuesWith(
                        RedisSerializationContext.SerializationPair.fromSerializer(jsonSerializer))
                .disableCachingNullValues();

        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(defaults)
                .withInitialCacheConfigurations(Map.of(
                        "flight-routes",   defaults.entryTtl(Duration.ofMinutes(30)),
                        "consumer-status", defaults.entryTtl(Duration.ofSeconds(10))
                ))
                .build();
    }
}
