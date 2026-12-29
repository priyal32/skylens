package skylens.backend.realtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

@Component
public class FlightWebSocketHandler extends TextWebSocketHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(FlightWebSocketHandler.class);

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final Set<WebSocketSession> sessions = new CopyOnWriteArraySet<>();

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        sessions.add(session);
        LOGGER.info("Flight WebSocket connected: {}", session.getId());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session);
        LOGGER.info("Flight WebSocket disconnected: {} (close code {}, reason: {})",
                session.getId(), status.getCode(), status.getReason());
    }

    public int getConnectionCount() {
        return sessions.size();
    }

    public void broadcast(FlightRealtimeUpdate update) {
        broadcastMessage(update);
    }

    public void broadcast(FlightZoneEntryAlert alert) {
        broadcastMessage(alert);
    }

    private void broadcastMessage(Object message) {
        String payload = toJson(message);
        for (WebSocketSession session : sessions) {
            send(session, payload);
        }
    }

    private String toJson(Object update) {
        try {
            return objectMapper.writeValueAsString(update);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Failed to serialize realtime flight update", exception);
        }
    }

    private void send(WebSocketSession session, String payload) {
        if (!session.isOpen()) {
            sessions.remove(session);
            return;
        }
        try {
            session.sendMessage(new TextMessage(payload));
        } catch (IOException exception) {
            sessions.remove(session);
            LOGGER.warn("Failed to send flight WebSocket message to {}", session.getId(), exception);
        }
    }
}
