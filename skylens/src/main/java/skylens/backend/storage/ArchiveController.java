package skylens.backend.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import skylens.backend.flight.FlightEvent;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Read path for S3-archived flight snapshots.
 * Only active when storage is enabled (requires the archive bucket to exist).
 *
 * GET /archive/snapshots?at=2024-03-15T14:00  — returns flights from the
 *   closest stored snapshot for the given UTC hour.
 *
 * GET /archive/available-hours?date=2024-03-15  — lists UTC hours that have
 *   at least one stored snapshot for the given date.
 */
@RestController
@RequestMapping("/archive")
@ConditionalOnProperty(prefix = "skylens.storage", name = "enabled", havingValue = "true")
public class ArchiveController {

    private static final Logger LOGGER = LoggerFactory.getLogger(ArchiveController.class);
    private static final DateTimeFormatter S3_HOUR = DateTimeFormatter.ofPattern("HH");
    private static final DateTimeFormatter S3_DAY  = DateTimeFormatter.ofPattern("dd");
    private static final DateTimeFormatter S3_MONTH = DateTimeFormatter.ofPattern("MM");
    private static final DateTimeFormatter S3_YEAR = DateTimeFormatter.ofPattern("uuuu");

    private final S3Client s3Client;
    private final ObjectMapper objectMapper;
    private final String archiveBucket;

    public ArchiveController(S3Client s3Client, ObjectMapper objectMapper, StorageProperties properties) {
        this.s3Client = s3Client;
        this.objectMapper = objectMapper;
        this.archiveBucket = properties.archiveBucket();
    }

    /** Lists UTC hours that have archived snapshots for a given date (yyyy-MM-dd). */
    @GetMapping("/available-hours")
    public List<String> availableHours(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) java.time.LocalDate date) {
        String prefix = "flights/year=" + date.getYear()
                + "/month=" + String.format("%02d", date.getMonthValue())
                + "/day=" + String.format("%02d", date.getDayOfMonth()) + "/";
        var response = s3Client.listObjectsV2(ListObjectsV2Request.builder()
                .bucket(archiveBucket)
                .prefix(prefix)
                .delimiter("/")
                .build());
        return response.commonPrefixes().stream()
                .map(cp -> {
                    String p = cp.prefix(); // e.g. flights/year=.../hour=14/
                    int idx = p.indexOf("hour=");
                    return idx >= 0 ? p.substring(idx + 5).replace("/", "") : null;
                })
                .filter(h -> h != null && !h.isBlank())
                .sorted()
                .toList();
    }

    /**
     * Returns the flights from the first stored snapshot for the given UTC hour.
     * Accepts ISO-8601 local date-time without timezone (interpreted as UTC),
     * e.g. 2024-03-15T14:00
     */
    @GetMapping("/snapshots")
    public ArchiveSnapshotResponse snapshotAt(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime at) {
        LocalDateTime utc = at; // treated as UTC
        String prefix = "flights/year=" + S3_YEAR.format(utc)
                + "/month=" + S3_MONTH.format(utc)
                + "/day=" + S3_DAY.format(utc)
                + "/hour=" + S3_HOUR.format(utc) + "/";

        var listing = s3Client.listObjectsV2(ListObjectsV2Request.builder()
                .bucket(archiveBucket)
                .prefix(prefix)
                .maxKeys(1)
                .build());

        if (listing.contents().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "No archived snapshot found for " + at + " UTC");
        }

        S3Object first = listing.contents().get(0);
        try {
            ResponseInputStream<?> stream = s3Client.getObject(
                    GetObjectRequest.builder().bucket(archiveBucket).key(first.key()).build());
            FlightArchiveRecord record = decompress(stream);
            return new ArchiveSnapshotResponse(
                    record.openSkyTime(),
                    record.archivedAt(),
                    record.schemaVersion(),
                    record.flights() == null ? List.of() : record.flights()
            );
        } catch (NoSuchKeyException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Archive object no longer available");
        } catch (IOException e) {
            LOGGER.error("Failed to read archive object {}: {}", first.key(), e.getMessage());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to read archive object");
        }
    }

    private FlightArchiveRecord decompress(InputStream compressed) throws IOException {
        try (GZIPInputStream gzip = new GZIPInputStream(compressed)) {
            return objectMapper.readValue(gzip, FlightArchiveRecord.class);
        }
    }

    public record ArchiveSnapshotResponse(
            long openSkyTime,
            java.time.Instant archivedAt,
            int schemaVersion,
            List<FlightEvent> flights
    ) {}
}
