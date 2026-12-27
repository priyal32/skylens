package skylens.backend.flight;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

@Service
public class FlightRouteService {

    private static final Logger LOGGER = LoggerFactory.getLogger(FlightRouteService.class);
    private static final Pattern IDENT_PATTERN = Pattern.compile("[A-Z0-9]{2,10}");
    private static final java.time.Duration CACHE_TTL = java.time.Duration.ofMinutes(30);
    private static final String PROVIDER = "ADSBDB";

    private final RestClient restClient;
    private final ConcurrentHashMap<String, CachedRoute> cache = new ConcurrentHashMap<>();
    private final AtomicReference<Map<String, FlightEvent>> activeFlights = new AtomicReference<>(Map.of());

    public FlightRouteService(
            @Value("${skylens.route-provider.base-url:https://api.adsbdb.com}") String baseUrl
    ) {
        this.restClient = RestClient.builder().baseUrl(baseUrl).build();
    }

    public FlightRouteDetails lookup(String icao24, String rawCallsign) {
        String callsign = normalizeIdent(rawCallsign);
        if (callsign == null) {
            return FlightRouteDetails.unavailable(rawCallsign, "invalid_callsign");
        }
        FlightEvent activeFlight = activeFlights.get().get(icao24 == null ? "" : icao24.toLowerCase(Locale.ROOT));
        if (activeFlight == null || !callsign.equals(normalizeIdent(activeFlight.callsign()))) {
            return FlightRouteDetails.unavailable(callsign, "not_in_latest_snapshot");
        }

        String cacheKey = callsign;
        CachedRoute cached = cache.get(cacheKey);
        if (cached != null && cached.expiresAt().isAfter(Instant.now())) {
            return cached.route();
        }

        FlightRouteDetails route = fetchRoute(callsign);
        if (!"provider_error".equals(route.status())) {
            cache.put(cacheKey, new CachedRoute(route, Instant.now().plus(CACHE_TTL)));
        }
        return route;
    }

    public void retainActiveFlights(Iterable<FlightEvent> flights) {
        var active = new java.util.HashMap<String, FlightEvent>();
        for (FlightEvent flight : flights) {
            if (normalizeIdent(flight.callsign()) != null && flight.icao24() != null) {
                active.put(flight.icao24().toLowerCase(Locale.ROOT), flight);
            }
        }
        activeFlights.set(Map.copyOf(active));
    }

    private FlightRouteDetails fetchRoute(String callsign) {
        try {
            JsonNode response = restClient.get()
                    .uri("/v0/callsign/{callsign}", callsign)
                    .retrieve()
                    .body(JsonNode.class);
            JsonNode route = response == null ? null : response.path("response").path("flightroute");
            if (route == null || route.isMissingNode() || route.isNull()) {
                return FlightRouteDetails.unavailable(callsign, "not_found");
            }

            JsonNode origin = route.path("origin");
            JsonNode destination = route.path("destination");
            if (origin.isMissingNode() || destination.isMissingNode() || origin.isNull() || destination.isNull()) {
                return FlightRouteDetails.unavailable(callsign, "route_unavailable");
            }
            return new FlightRouteDetails(
                    callsign,
                    "matched",
                    text(route.path("airline"), "name"),
                    firstText(origin, "iata_code", "icao_code"),
                    text(origin, "name"),
                    firstText(origin, "municipality", "country_name"),
                    firstText(destination, "iata_code", "icao_code"),
                    text(destination, "name"),
                    firstText(destination, "municipality", "country_name"),
                    PROVIDER,
                    true
            );
        } catch (HttpClientErrorException.NotFound exception) {
            return FlightRouteDetails.unavailable(callsign, "not_found");
        } catch (RestClientException exception) {
            LOGGER.warn("Flight route lookup failed for callsign {}: {}", callsign, exception.getMessage());
            return FlightRouteDetails.unavailable(callsign, "provider_error");
        }
    }

    private static String normalizeIdent(String rawCallsign) {
        if (rawCallsign == null) return null;
        String callsign = rawCallsign.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
        return IDENT_PATTERN.matcher(callsign).matches() ? callsign : null;
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            String value = text(node, field);
            if (value != null) return value;
        }
        return null;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() || value.asText().isBlank() ? null : value.asText();
    }

    private record CachedRoute(FlightRouteDetails route, Instant expiresAt) { }
}
