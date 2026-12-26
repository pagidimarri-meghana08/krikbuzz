package com.krikbuzz.app;

import com.krikbuzz.core.Hub;
import com.krikbuzz.core.MatchService;
import java.util.Map;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;

/** /ws?matchId=demo&since=42. The feed is public and read-only; writes go through the REST API. */
@Configuration
@EnableWebSocket
public class Sockets extends TextWebSocketHandler implements WebSocketConfigurer {
    private final MatchService service;
    public Sockets(MatchService service) { this.service = service; }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(this, "/ws").setAllowedOriginPatterns("*");
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        Map<String, String> q = UriComponentsBuilder.fromUri(session.getUri()).build().getQueryParams().toSingleValueMap();
        String matchId = q.get("matchId");
        Long since = null;
        try { if (q.get("since") != null) since = Long.parseLong(q.get("since")); } catch (NumberFormatException ignored) { }
        if (matchId == null || !service.matches.containsKey(matchId)) { session.close(CloseStatus.BAD_DATA); return; }
        Hub.Client client = service.hub.connect(matchId, since, new Hub.Sink() {
            @Override public void send(String text) throws Exception {
                synchronized (session) { session.sendMessage(new TextMessage(text)); } // pong shares the socket
            }
            @Override public void close() {
                try { session.close(CloseStatus.SERVICE_RESTARTED); } catch (Exception ignored) { }
            }
        });
        session.getAttributes().put("client", client);
    }

    /** Heartbeat: lets the page detect dead mobile connections and measure its clock offset. */
    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        Hub.Client client = (Hub.Client) session.getAttributes().get("client");
        if (client != null && message.getPayload().equals("ping"))
            client.offer(new Hub.Frame(-1, "{\"type\":\"pong\",\"ts\":" + System.currentTimeMillis() + "}"));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Hub.Client client = (Hub.Client) session.getAttributes().get("client");
        if (client != null) client.close();
    }
}
