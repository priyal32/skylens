package skylens.backend.storage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;
import skylens.backend.flight.FlightEvent;
import skylens.backend.flight.FlightUpdateMessage;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

@Service
@ConditionalOnProperty(prefix = "skylens.storage", name = "enabled", havingValue = "true")
public class FlightStorageService {

    private static final Logger LOGGER = LoggerFactory.getLogger(FlightStorageService.class);
    private static final DateTimeFormatter YEAR = DateTimeFormatter.ofPattern("uuuu").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH").withZone(ZoneOffset.UTC);

    private final DynamoDbClient dynamoDbClient;
    private final S3Client s3Client;
    private final ObjectMapper objectMapper;
    private final String latestFlightsTable;
    private final String archiveBucket;
    private final long latestFlightTtlSeconds;

    public FlightStorageService(
            DynamoDbClient dynamoDbClient,
            S3Client s3Client,
            ObjectMapper objectMapper,
            StorageProperties properties
    ) {
        Assert.hasText(properties.latestFlightsTable(), "skylens.storage.latest-flights-table must be configured");
        Assert.hasText(properties.archiveBucket(), "skylens.storage.archive-bucket must be configured when storage is enabled");
        Assert.isTrue(properties.latestFlightTtlSeconds() > 0,
                "skylens.storage.latest-flight-ttl-seconds must be greater than zero");
        this.dynamoDbClient = dynamoDbClient;
        this.s3Client = s3Client;
        this.objectMapper = objectMapper;
        this.latestFlightsTable = properties.latestFlightsTable();
        this.archiveBucket = properties.archiveBucket();
        this.latestFlightTtlSeconds = properties.latestFlightTtlSeconds();
    }

    /** Persist latest aircraft records first, then archive the complete normalized snapshot. */
    public void persist(FlightUpdateMessage snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("Flight snapshot is required");
        }
        if (snapshot.flights() != null) {
            snapshot.flights().forEach(flight -> storeLatestFlight(flight, snapshot.openSkyTime()));
        }
        archiveSnapshot(snapshot);
    }

    private void storeLatestFlight(FlightEvent flight, long snapshotTime) {
        if (flight == null || flight.icao24() == null || flight.icao24().isBlank()) {
            LOGGER.debug("Skipping latest-flight record without an ICAO24 identifier");
            return;
        }

        String icao24 = flight.icao24().trim().toLowerCase(Locale.ROOT);
        Map<String, AttributeValue> item = toDynamoItem(flight, icao24, snapshotTime);
        PutItemRequest request = PutItemRequest.builder()
                .tableName(latestFlightsTable)
                .item(item)
                .conditionExpression("attribute_not_exists(#snapshotTime) OR #snapshotTime <= :incomingSnapshotTime")
                .expressionAttributeNames(Map.of("#snapshotTime", "snapshotTime"))
                .expressionAttributeValues(Map.of(
                        ":incomingSnapshotTime", AttributeValue.builder().n(Long.toString(snapshotTime)).build()
                ))
                .build();
        try {
            dynamoDbClient.putItem(request);
        } catch (ConditionalCheckFailedException staleSnapshot) {
            LOGGER.debug("Ignoring stale flight update for ICAO24 {} at snapshot {}", icao24, snapshotTime);
        }
    }

    private Map<String, AttributeValue> toDynamoItem(FlightEvent flight, String icao24, long snapshotTime) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("icao24", string(icao24));
        item.put("snapshotTime", number(snapshotTime));
        item.put("expiresAt", number(snapshotTime + latestFlightTtlSeconds));
        putString(item, "callsign", flight.callsign());
        putString(item, "originCountry", flight.originCountry());
        putNumber(item, "longitude", flight.longitude());
        putNumber(item, "latitude", flight.latitude());
        putNumber(item, "barometricAltitude", flight.barometricAltitude());
        putNumber(item, "geometricAltitude", flight.geometricAltitude());
        putNumber(item, "velocity", flight.velocity());
        putNumber(item, "heading", flight.heading());
        putNumber(item, "verticalRate", flight.verticalRate());
        if (flight.onGround() != null) {
            item.put("onGround", AttributeValue.builder().bool(flight.onGround()).build());
        }
        putNumber(item, "observedAt", flight.observedAt());
        putNumber(item, "positionUpdatedAt", flight.positionUpdatedAt());
        putString(item, "squawk", flight.squawk());
        putNumber(item, "positionSource", flight.positionSource());
        return item;
    }

    private void archiveSnapshot(FlightUpdateMessage snapshot) {
        FlightArchiveRecord archiveRecord = new FlightArchiveRecord(
                1,
                snapshot.openSkyTime(),
                Instant.now(),
                snapshot.flights() == null ? java.util.List.of() : snapshot.flights()
        );
        byte[] compressedJson = gzip(toJson(archiveRecord));
        Instant snapshotInstant = Instant.ofEpochSecond(snapshot.openSkyTime());
        String objectKey = "flights/year=" + YEAR.format(snapshotInstant)
                + "/month=" + MONTH.format(snapshotInstant)
                + "/day=" + DAY.format(snapshotInstant)
                + "/hour=" + HOUR.format(snapshotInstant)
                + "/snapshot-" + snapshot.openSkyTime() + ".json.gz";

        s3Client.putObject(
                PutObjectRequest.builder()
                        .bucket(archiveBucket)
                        .key(objectKey)
                        .contentType("application/json")
                        .contentEncoding("gzip")
                        .build(),
                RequestBody.fromBytes(compressedJson)
        );
        LOGGER.info("Archived flight snapshot {} to s3://{}/{}", snapshot.openSkyTime(), archiveBucket, objectKey);
    }

    private byte[] toJson(FlightArchiveRecord archiveRecord) {
        try {
            return objectMapper.writeValueAsBytes(archiveRecord);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Failed to serialize flight snapshot for S3 archive", exception);
        }
    }

    private static byte[] gzip(byte[] json) {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            gzip.write(json);
            gzip.finish();
            return bytes.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to compress flight snapshot for S3 archive", exception);
        }
    }

    private static void putString(Map<String, AttributeValue> item, String key, String value) {
        if (value != null && !value.isBlank()) {
            item.put(key, string(value));
        }
    }

    private static void putNumber(Map<String, AttributeValue> item, String key, Number value) {
        if (value != null) {
            item.put(key, number(value));
        }
    }

    private static AttributeValue string(String value) {
        return AttributeValue.builder().s(value).build();
    }

    private static AttributeValue number(Number value) {
        return AttributeValue.builder().n(value.toString()).build();
    }
}
