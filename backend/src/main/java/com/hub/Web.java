package com.hub;

import org.springframework.security.core.Authentication;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@RestController
@RequestMapping("/api")
public class Web {
    public record NewDevice(String name, String allowedCommands, String mac) { }
    public record Run(String name) { }
    public record Ingest(String severity, String message) { }

    private final Hub hub;
    private final Repos.Devices devices;
    private final Repos.Cmds cmds;
    private final Repos.Events events;

    public Web(Hub hub, Repos.Devices d, Repos.Cmds c, Repos.Events e) { this.hub = hub; devices = d; cmds = c; events = e; }

    @GetMapping("/devices") public List<Domain.Device> devices() { return devices.findAll(); }

    @PostMapping("/devices")
    public Map<String, Object> addDevice(@RequestBody NewDevice b) {
        var d = new Domain.Device();
        d.name = b.name();
        d.mac = b.mac();
        d.allowedCommands = Arrays.stream(Optional.ofNullable(b.allowedCommands()).orElse("").split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).reduce((x, y) -> x + "," + y).orElse("");
        d.token = UUID.randomUUID().toString().replace("-", "");
        d = devices.save(d);
        return Map.of("device", d, "token", d.token);       // token is shown once
    }

    @PostMapping("/devices/{id}/commands")
    public Domain.Cmd run(@PathVariable Long id, @RequestBody Run b, Authentication auth) {
        boolean admin = auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN"));
        return hub.submit(id, b.name(), auth.getName(), admin);
    }

    @DeleteMapping("/devices/{id}")
    public void deleteDevice(@PathVariable Long id) { devices.deleteById(id); }

    @GetMapping("/commands") public List<Domain.Cmd> commands() { return cmds.findTop30ByOrderByIdDesc(); }
    @GetMapping("/events") public List<Domain.Event> events() { return events.findTop50ByOrderByIdDesc(); }

    /** Any script can post an alert: curl -H "X-Device-Token: ..." -d '{"severity":"ERROR","message":"backup failed"}' */
    @PostMapping("/ingest")
    public Domain.Event ingest(@RequestHeader("X-Device-Token") String token, @RequestBody Ingest b) {
        var d = devices.findByToken(token).orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        return hub.event(d.id, Optional.ofNullable(b.severity()).orElse("INFO").toUpperCase(), b.message());
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() { return hub.subscribe(); }

    @DeleteMapping("/history")
    public void clearHistory() { cmds.deleteAllInBatch(); events.deleteAllInBatch(); }
}

@Configuration
@EnableWebSocket
class Config implements WebMvcConfigurer, WebSocketConfigurer {
    private final AgentSocket agentSocket;
    Config(AgentSocket a) { this.agentSocket = a; }

    @Override public void addCorsMappings(CorsRegistry r) {
        r.addMapping("/api/**").allowedOrigins("http://localhost:3000", "http://192.168.1.10:3000").allowedMethods("*").allowedHeaders("*").exposedHeaders("WWW-Authenticate");        
    }
    @Override public void registerWebSocketHandlers(WebSocketHandlerRegistry r) {
        r.addHandler(agentSocket, "/agent").setAllowedOrigins("*");
    }
}
