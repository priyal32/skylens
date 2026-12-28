package skylens.backend.flight;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class FlightRouteService {

    private static final Logger LOGGER = LoggerFactory.getLogger(FlightRouteService.class);
    private static final Pattern IDENT_PATTERN = Pattern.compile("[A-Z0-9]{2,10}");
    private static final java.time.Duration CACHE_TTL = java.time.Duration.ofMinutes(30);
    private static final long BATCH_WINDOW_SECONDS = 30;
    private static final String PROVIDER = "ADSB.im";
    private static final String USER_AGENT = "SkyLens/0.1 (contact: https://github.com/priyal32/skylens)";

    private final RestClient restClient;
    private final ObjectMapper responseMapper = new ObjectMapper();
    private final ConcurrentHashMap<String, CachedRoute> cache = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicReference<Map<String, FlightEvent>> activeFlights =
            new java.util.concurrent.atomic.AtomicReference<>(Map.of());
    private final ScheduledExecutorService batchExecutor = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "skylens-route-batcher");
        thread.setDaemon(true);
        return thread;
    });
    private final Object batchLock = new Object();
    private final Map<String, PendingLookup> pendingLookups = new LinkedHashMap<>();
    private final Set<String> inFlightLookups = new HashSet<>();
    private ScheduledFuture<?> scheduledFlush;

    public FlightRouteService(
            @Value("${skylens.route-provider.base-url:http://adsb.im}") String baseUrl
    ) {
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .defaultHeader(HttpHeaders.USER_AGENT, USER_AGENT)
                .build();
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

        CachedRoute cached = cache.get(callsign);
        if (cached != null && cached.expiresAt().isAfter(Instant.now())) {
            return cached.route();
        }

        synchronized (batchLock) {
            if (!inFlightLookups.contains(callsign)) {
                pendingLookups.putIfAbsent(callsign, new PendingLookup(activeFlight));
            }
            if (!pendingLookups.isEmpty() && scheduledFlush == null) {
                scheduledFlush = batchExecutor.schedule(this::flushBatch,
                        BATCH_WINDOW_SECONDS, TimeUnit.SECONDS);
            }
        }
        return FlightRouteDetails.unavailable(callsign, "pending");
    }

    public void retainActiveFlights(Iterable<FlightEvent> flights) {
        var active = new HashMap<String, FlightEvent>();
        for (FlightEvent flight : flights) {
            if (normalizeIdent(flight.callsign()) != null && flight.icao24() != null) {
                active.put(flight.icao24().toLowerCase(Locale.ROOT), flight);
            }
        }
        activeFlights.set(Map.copyOf(active));
    }

    private void flushBatch() {
        Map<String, PendingLookup> batch;
        synchronized (batchLock) {
            batch = new LinkedHashMap<>(pendingLookups);
            pendingLookups.clear();
            inFlightLookups.addAll(batch.keySet());
            scheduledFlush = null;
        }
        if (batch.isEmpty()) return;

        try {
            List<Map<String, Object>> planes = new ArrayList<>();
            for (Map.Entry<String, PendingLookup> entry : batch.entrySet()) {
                FlightEvent flight = entry.getValue().flight();
                Map<String, Object> plane = new HashMap<>();
                plane.put("callsign", entry.getKey());
                if (flight.latitude() != null) plane.put("lat", flight.latitude());
                if (flight.longitude() != null) plane.put("lng", flight.longitude());
                planes.add(plane);
            }

            String responseBody = restClient.post()
                    .uri("/api/0/routeset")
                    .body(Map.of("planes", planes))
                    .retrieve()
                    .body(String.class);
            JsonNode response = responseBody == null ? null : responseMapper.readTree(responseBody);
            Map<String, List<JsonNode>> routesByCallsign = routesByCallsign(response);
            for (Map.Entry<String, PendingLookup> entry : batch.entrySet()) {
                FlightRouteDetails route = toRoute(entry.getKey(), routesByCallsign.get(entry.getKey()));
                cache(entry.getKey(), route);
            }
        } catch (RestClientException exception) {
            LOGGER.warn("Flight route batch failed for {} callsign(s) ({}): {}", batch.size(),
                    exception.getClass().getSimpleName(), exception.getMessage());
            batch.keySet().forEach(callsign -> cache(callsign,
                    FlightRouteDetails.unavailable(callsign, "provider_error")));
        } catch (RuntimeException exception) {
            LOGGER.warn("Could not process ADSB.im route batch for {} callsign(s): {}", batch.size(),
                    exception.getMessage());
            batch.keySet().forEach(callsign -> cache(callsign,
                    FlightRouteDetails.unavailable(callsign, "provider_error")));
        } catch (java.io.IOException exception) {
            LOGGER.warn("Could not parse ADSB.im route response for {} callsign(s): {}", batch.size(),
                    exception.getMessage());
            batch.keySet().forEach(callsign -> cache(callsign,
                    FlightRouteDetails.unavailable(callsign, "provider_error")));
        } finally {
            synchronized (batchLock) {
                inFlightLookups.removeAll(batch.keySet());
                if (!pendingLookups.isEmpty() && scheduledFlush == null) {
                    scheduledFlush = batchExecutor.schedule(this::flushBatch,
                            BATCH_WINDOW_SECONDS, TimeUnit.SECONDS);
                }
            }
        }
    }

    private void cache(String callsign, FlightRouteDetails route) {
        java.time.Duration ttl = "provider_error".equals(route.status())
                ? java.time.Duration.ofSeconds(30)
                : CACHE_TTL;
        cache.put(callsign, new CachedRoute(route, Instant.now().plus(ttl)));
    }

    private static Map<String, List<JsonNode>> routesByCallsign(JsonNode response) {
        Map<String, List<JsonNode>> routes = new HashMap<>();
        if (response == null || !response.isArray()) return routes;
        for (JsonNode route : response) {
            String callsign = normalizeIdent(text(route, "callsign"));
            if (callsign != null) routes.computeIfAbsent(callsign, ignored -> new ArrayList<>()).add(route);
        }
        return routes;
    }

    private static FlightRouteDetails toRoute(String callsign, List<JsonNode> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return FlightRouteDetails.unavailable(callsign, "not_found");
        }
        JsonNode route = candidates.stream()
                .filter(candidate -> Boolean.TRUE.equals(plausible(candidate)))
                .findFirst()
                .orElse(candidates.get(0));
        JsonNode airports = route.path("_airports");
        if (!airports.isArray() || airports.size() < 2) {
            return FlightRouteDetails.unavailable(callsign, "not_found");
        }
        JsonNode origin = airports.get(0);
        JsonNode destination = airports.get(airports.size() - 1);
        Boolean isPlausible = plausible(route);
        return new FlightRouteDetails(
                callsign,
                Boolean.TRUE.equals(isPlausible) ? "matched" : "uncertain",
                text(route, "airline_code"),
                firstText(origin, "iata", "icao"),
                text(origin, "name"),
                firstText(origin, "location", "country"),
                firstText(destination, "iata", "icao"),
                text(destination, "name"),
                firstText(destination, "location", "country"),
                PROVIDER,
                isPlausible
        );
    }

    private static Boolean plausible(JsonNode route) {
        JsonNode value = route.path("plausible");
        if (value.isBoolean()) return value.asBoolean();
        if (value.isNumber()) return value.asInt() != 0;
        return null;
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

    @PreDestroy
    void stopBatchExecutor() {
        batchExecutor.shutdownNow();
    }

    private record PendingLookup(FlightEvent flight) { }

    private record CachedRoute(FlightRouteDetails route, Instant expiresAt) { }
}
