package skylens.backend.flight;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

@Component
public class FlightEventMapper {

    private static final int ICAO24 = 0;
    private static final int CALLSIGN = 1;
    private static final int ORIGIN_COUNTRY = 2;
    private static final int TIME_POSITION = 3;
    private static final int LAST_CONTACT = 4;
    private static final int LONGITUDE = 5;
    private static final int LATITUDE = 6;
    private static final int BAROMETRIC_ALTITUDE = 7;
    private static final int ON_GROUND = 8;
    private static final int VELOCITY = 9;
    private static final int TRUE_TRACK = 10;
    private static final int VERTICAL_RATE = 11;
    private static final int GEOMETRIC_ALTITUDE = 13;
    private static final int SQUAWK = 14;
    private static final int POSITION_SOURCE = 16;

    public List<FlightEvent> toFlightEvents(OpenSkyStatesResponse snapshot) {
        if (snapshot.states() == null) {
            return List.of();
        }

        return snapshot.states().stream()
                .map(this::toFlightEvent)
                .filter(Objects::nonNull)
                .toList();
    }

    private FlightEvent toFlightEvent(List<Object> state) {
        Double longitude = getDouble(state, LONGITUDE);
        Double latitude = getDouble(state, LATITUDE);
        if (longitude == null || latitude == null) {
            return null;
        }

        return new FlightEvent(
                getString(state, ICAO24),
                getString(state, CALLSIGN),
                getString(state, ORIGIN_COUNTRY),
                longitude,
                latitude,
                getDouble(state, BAROMETRIC_ALTITUDE),
                getDouble(state, VELOCITY),
                getDouble(state, TRUE_TRACK),
                getDouble(state, VERTICAL_RATE),
                getBoolean(state, ON_GROUND),
                getLong(state, LAST_CONTACT),
                getLong(state, TIME_POSITION),
                getDouble(state, GEOMETRIC_ALTITUDE),
                getString(state, SQUAWK),
                getInteger(state, POSITION_SOURCE)
        );
    }

    private String getString(List<Object> state, int index) {
        Object value = getValue(state, index);
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }

    private Double getDouble(List<Object> state, int index) {
        Object value = getValue(state, index);
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        return null;
    }

    private Long getLong(List<Object> state, int index) {
        Object value = getValue(state, index);
        if (value instanceof Number number) {
            return number.longValue();
        }
        return null;
    }

    private Integer getInteger(List<Object> state, int index) {
        Object value = getValue(state, index);
        return value instanceof Number number ? number.intValue() : null;
    }

    private Boolean getBoolean(List<Object> state, int index) {
        Object value = getValue(state, index);
        if (value instanceof Boolean bool) {
            return bool;
        }
        return null;
    }

    private Object getValue(List<Object> state, int index) {
        if (state == null || state.size() <= index) {
            return null;
        }
        return state.get(index);
    }
}
