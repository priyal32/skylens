package skylens.backend.flight;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Fetches live aircraft state vectors from the OpenSky REST API.
 *
 * A Resilience4j circuit breaker named "opensky" wraps every call. When OpenSky
 * returns repeated failures the breaker opens and the fallback immediately
 * throws an informative exception instead of blocking threads waiting on a
 * slow or unreachable endpoint. The breaker configuration lives in
 * application.properties under resilience4j.circuitbreaker.instances.opensky.*
 */
@Service
public class OpenSkyFlightService {

    private static final Logger LOGGER = LoggerFactory.getLogger(OpenSkyFlightService.class);

    private final RestClient openSkyRestClient;

    public OpenSkyFlightService(RestClient openSkyRestClient) {
        this.openSkyRestClient = openSkyRestClient;
    }

    @CircuitBreaker(name = "opensky", fallbackMethod = "fallback")
    public OpenSkyStatesResponse getFlights(Double lamin, Double lomin, Double lamax, Double lomax) {
        return openSkyRestClient.get()
                .uri(uriBuilder -> {
                    var builder = uriBuilder.path("/states/all");
                    if (lamin != null) builder.queryParam("lamin", lamin);
                    if (lomin != null) builder.queryParam("lomin", lomin);
                    if (lamax != null) builder.queryParam("lamax", lamax);
                    if (lomax != null) builder.queryParam("lomax", lomax);
                    return builder.build();
                })
                .retrieve()
                .body(OpenSkyStatesResponse.class);
    }

    // Called by Resilience4j when the circuit is open or when retries are exhausted
    @SuppressWarnings("unused")
    private OpenSkyStatesResponse fallback(Double lamin, Double lomin, Double lamax, Double lomax, Exception cause) {
        LOGGER.warn("OpenSky circuit breaker active — returning empty snapshot. Cause: {}", cause.getMessage());
        throw new RestClientException(
                "OpenSky is temporarily unavailable. The circuit breaker is open. Try again in a moment.");
    }
}
