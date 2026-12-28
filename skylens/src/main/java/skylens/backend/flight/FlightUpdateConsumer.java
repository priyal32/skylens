package skylens.backend.flight;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import skylens.backend.location.WatchZone;
import skylens.backend.location.WatchZoneService;
import skylens.backend.realtime.FlightZoneEntryAlert;
import skylens.backend.realtime.FlightRealtimeUpdate;
import skylens.backend.realtime.FlightWebSocketHandler;

import java.util.List;

@Component
public class FlightUpdateConsumer {

    private static final Logger LOGGER = LoggerFactory.getLogger(FlightUpdateConsumer.class);

    private final FlightConsumerStatusService statusService;
    private final FlightProximityFilter flightProximityFilter;
    private final FlightWebSocketHandler flightWebSocketHandler;
    private final WatchZoneService watchZoneService;
    private final FlightNotificationTracker flightNotificationTracker;
    private final FlightRouteService flightRouteService;
    private final PositionHistoryService positionHistoryService;
    private final int maxBroadcastFlights;

    public FlightUpdateConsumer(
            FlightConsumerStatusService statusService,
            FlightProximityFilter flightProximityFilter,
            FlightWebSocketHandler flightWebSocketHandler,
            WatchZoneService watchZoneService,
            FlightNotificationTracker flightNotificationTracker,
            FlightRouteService flightRouteService,
            PositionHistoryService positionHistoryService,
            @Value("${skylens.realtime.max-broadcast-flights}") int maxBroadcastFlights
    ) {
        this.statusService = statusService;
        this.flightProximityFilter = flightProximityFilter;
        this.flightWebSocketHandler = flightWebSocketHandler;
        this.watchZoneService = watchZoneService;
        this.flightNotificationTracker = flightNotificationTracker;
        this.flightRouteService = flightRouteService;
        this.positionHistoryService = positionHistoryService;
        this.maxBroadcastFlights = maxBroadcastFlights;
    }

    @KafkaListener(
            topics = "${skylens.kafka.flight-updates-topic}",
            groupId = "${skylens.kafka.consumer.group-id}",
            autoStartup = "${skylens.kafka.consumer.enabled:false}"
    )
    public void consumeFlightUpdate(FlightUpdateMessage snapshot) {
        FlightConsumerStatus status = statusService.recordSnapshot(snapshot);
        List<FlightEvent> flights = snapshot.flights() == null ? List.of() : snapshot.flights();
        positionHistoryService.record(flights, snapshot.openSkyTime());
        flightRouteService.retainActiveFlights(flights);
        int stateCount = flights.size();
        WatchZone watchZone = watchZoneService.getCurrentZone();
        List<FlightEvent> broadcastFlights = flights.stream()
                .limit(maxBroadcastFlights)
                .toList();
        List<NearbyFlightEvent> nearbyFlights = flightProximityFilter.nearbyFlights(flights, watchZone);
        List<NearbyFlightEvent> enteredFlights = flightNotificationTracker.detectEntries(nearbyFlights);
        for (NearbyFlightEvent enteredFlight : enteredFlights) {
            FlightEvent flight = enteredFlight.flight();
            String icao24 = flight.icao24().trim().toLowerCase(java.util.Locale.ROOT);
            LOGGER.info("Aircraft entered watch zone: callsign={}, icao24={}, distanceKm={}",
                    flight.callsign(),
                    flight.icao24(),
                    Math.round(enteredFlight.distanceKm() * 10.0) / 10.0);
            flightWebSocketHandler.broadcast(new FlightZoneEntryAlert(
                    "zone-entry",
                    icao24 + ":" + snapshot.openSkyTime(),
                    status.lastReceivedAt(),
                    snapshot.openSkyTime(),
                    flight.icao24(),
                    flight.callsign(),
                    enteredFlight.distanceKm(),
                    watchZone
            ));
        }
        List<NearbyFlightEvent> broadcastNearbyFlights = nearbyFlights.stream()
                .limit(maxBroadcastFlights)
                .toList();
        flightWebSocketHandler.broadcast(new FlightRealtimeUpdate(
                "flight-snapshot",
                status.snapshotsConsumed(),
                stateCount,
                flights.size(),
                nearbyFlights.size(),
                watchZone,
                snapshot.openSkyTime(),
                status.lastReceivedAt(),
                broadcastFlights,
                broadcastNearbyFlights
        ));
        LOGGER.info(
                "Consumed OpenSky flight snapshot with {} aircraft states, {} positioned flights, and {} nearby flights",
                stateCount,
                flights.size(),
                nearbyFlights.size()
        );
    }
}
