package skylens.backend.realtime;

public record RealtimeStatus(
        String endpoint,
        int activeConnections
) {
}
