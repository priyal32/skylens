package skylens.backend.flight;

import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
public class OpenSkyFlightService {

    private final RestClient openSkyRestClient;

    public OpenSkyFlightService(RestClient openSkyRestClient) {
        this.openSkyRestClient = openSkyRestClient;
    }

    public OpenSkyStatesResponse getFlights(Double lamin, Double lomin, Double lamax, Double lomax) {
        return openSkyRestClient.get()
                .uri(uriBuilder -> {
                    var builder = uriBuilder.path("/states/all");
                    if (lamin != null) {
                        builder.queryParam("lamin", lamin);
                    }
                    if (lomin != null) {
                        builder.queryParam("lomin", lomin);
                    }
                    if (lamax != null) {
                        builder.queryParam("lamax", lamax);
                    }
                    if (lomax != null) {
                        builder.queryParam("lomax", lomax);
                    }
                    return builder.build();
                })
                .retrieve()
                .body(OpenSkyStatesResponse.class);
    }
}
