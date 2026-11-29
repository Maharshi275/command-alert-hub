package com.hub;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Core logic: device presence, command dispatch, event routing, live dashboard push. */
@Service
public class Hub {
    private final Repos.Devices devices;
    private final Repos.Cmds cmds;
    private final Repos.Events events;
    private final ObjectMapper om;
    private final Map<Long, WebSocketSession> sessions = new ConcurrentHashMap<>();
    private final List<SseEmitter> emitters = new CopyOnWriteArrayList<>();
    private final Repos.Defs defs;
    @Value("${hub.webhook-url:}") private String webhook;

    public Hub(Repos.Devices d, Repos.Cmds c, Repos.Events e, Repos.Defs defs, ObjectMapper om) {
        this.devices = d; this.cmds = c; this.events = e; this.defs = defs; this.om = om;
    }

    // ---- dashboard live stream (SSE) ----
    public SseEmitter subscribe() {
        var e = new SseEmitter(0L);
        emitters.add(e);
        e.onCompletion(() -> emitters.remove(e));
        e.onTimeout(() -> emitters.remove(e));
        e.onError(x -> emitters.remove(e));
        return e;
    }

    private void push(String type, Object data) {
        for (var e : emitters) {
            try { e.send(SseEmitter.event().name(type).data(data)); }
            catch (Exception ex) { emitters.remove(e); }
        }
    }
    
    public void announceLogout(String username, String keepSid, String reason) {
        push("logout", Map.of("username", username, "keep", keepSid, "reason", reason));
    }
    // ---- commands ----
    public Domain.Cmd submit(Long deviceId, String name, String user, boolean admin) {
        var d = devices.findById(deviceId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var def = defs.findByDeviceIdAndName(deviceId, name)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "This command does not exist on this device"));
        if (!admin && !def.operatorCanRun) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Your role is not allowed to run this command");
        var c = new Domain.Cmd();
        c.deviceId = deviceId; c.name = name; c.requestedBy = user; c.queuedAt = Instant.now();
        c = cmds.save(c);
        push("command", c);
        event(d.id, "INFO", user + " ran '" + name + "'");   // audit trail
        dispatch(d, c);
        return c;
    }

    private void dispatch(Domain.Device d, Domain.Cmd c) {
        var s = sessions.get(d.id);
        if (s == null || !s.isOpen()) return;                 // stays QUEUED until the agent reconnects
        try {
            String script = defs.findByDeviceIdAndName(d.id, c.name).map(x -> x.script).orElse("");
            String json = om.writeValueAsString(Map.of("type", "run", "commandId", c.id, "name", c.name, "script", script));
            synchronized (s) { s.sendMessage(new TextMessage(json)); }
            c.status = "DELIVERED"; c.deliveredAt = Instant.now();
            cmds.save(c); push("command", c);
        } catch (Exception ignored) { }
    }

    // ---- agent connection lifecycle ----
    public void connected(Domain.Device d, WebSocketSession s) {
        sessions.put(d.id, s);
        d.online = true; d.lastSeen = Instant.now();
        devices.save(d); push("device", d);
        event(d.id, "INFO", "Device came online");
        cmds.findByDeviceIdAndStatusOrderById(d.id, "QUEUED").forEach(c -> dispatch(d, c));
    }

    public void disconnected(Domain.Device d, WebSocketSession s) {
        if (!sessions.remove(d.id, s)) return;                // already replaced by a newer connection
        d.online = false;
        devices.save(d); push("device", d);
        event(d.id, "WARN", "Device went offline");
    }

    public void message(Domain.Device d, JsonNode m) {
        switch (m.path("type").asText()) {
            case "heartbeat" -> {
                d.lastSeen = Instant.now(); d.lastStats = m.path("stats").toString();
                devices.save(d); push("device", d);
            }
            case "event" -> event(d.id, m.path("severity").asText("INFO"), m.path("message").asText());
            case "result" -> cmds.findById(m.path("commandId").asLong()).ifPresent(c -> {
                if (!d.id.equals(c.deviceId)) return;         // an agent can only report on its own commands
                String st = m.path("status").asText();
                if (!List.of("RUNNING", "SUCCESS", "FAILED").contains(st)) return;
                if (st.equals("RUNNING")) c.startedAt = Instant.now();
                else { c.finishedAt = Instant.now(); c.output = trunc(m.path("output").asText(), 4000); }
                c.status = st;
                cmds.save(c); push("command", c);
                if (st.equals("FAILED")) event(d.id, "ERROR", "Command '" + c.name + "' failed");
            });
            default -> { }
        }
    }

    // ---- events / alerts ----
    public Domain.Event event(Long deviceId, String severity, String message) {
        var e = new Domain.Event();
        e.deviceId = deviceId; e.severity = severity; e.message = trunc(message, 1000); e.createdAt = Instant.now();
        e = events.save(e);
        push("event", e);
        if (!webhook.isBlank() && !"INFO".equals(severity)) forward(e);
        return e;
    }

    private void forward(Domain.Event e) {
        try {
            String body = om.writeValueAsString(Map.of("text", "[" + e.severity + "] device " + e.deviceId + ": " + e.message));
            var req = HttpRequest.newBuilder(URI.create(webhook)).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            HttpClient.newHttpClient().sendAsync(req, HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) { }
    }

    private static String trunc(String s, int n) { return s.length() > n ? s.substring(0, n) : s; }
}
