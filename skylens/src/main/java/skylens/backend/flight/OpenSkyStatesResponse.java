package skylens.backend.flight;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record OpenSkyStatesResponse(
        long time,
        List<List<Object>> states
) {
}
