package com.hub;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/** WebSocket endpoint /agent. Agents connect OUTBOUND with the header "X-Device-Token: <device token>" (not Authorization, which the JWT filter would reject). */
@Component
public class AgentSocket extends TextWebSocketHandler {
    private final Hub hub;
    private final Repos.Devices devices;
    private final ObjectMapper om;

    public AgentSocket(Hub hub, Repos.Devices devices, ObjectMapper om) { this.hub = hub; this.devices = devices; this.om = om; }

    @Override public void afterConnectionEstablished(WebSocketSession s) throws Exception {
        String token = s.getHandshakeHeaders().getFirst("X-Device-Token");
        var dev = token != null ? devices.findByToken(token.trim()) : java.util.Optional.<Domain.Device>empty();
        if (dev.isEmpty()) { s.close(CloseStatus.POLICY_VIOLATION); return; }
        s.getAttributes().put("deviceId", dev.get().id);
        hub.connected(dev.get(), s);
    }

    @Override protected void handleTextMessage(WebSocketSession s, TextMessage msg) throws Exception {
        Long id = (Long) s.getAttributes().get("deviceId");
        if (id == null) return;
        devices.findById(id).ifPresent(d -> {
            try { hub.message(d, om.readTree(msg.getPayload())); } catch (Exception ignored) { }
        });
    }

    @Override public void afterConnectionClosed(WebSocketSession s, CloseStatus st) {
        Long id = (Long) s.getAttributes().get("deviceId");
        if (id != null) devices.findById(id).ifPresent(d -> hub.disconnected(d, s));
    }
}
