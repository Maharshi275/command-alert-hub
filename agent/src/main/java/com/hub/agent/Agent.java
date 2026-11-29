package com.hub.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.File;
import java.io.FileInputStream;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.*;

/** Connects OUTBOUND to the hub, so no open ports are needed on the device. Evolved from the old MessengerClient. */
public class Agent {
    static final ObjectMapper om = new ObjectMapper();
    static final Properties cfg = new Properties();
    static final ExecutorService pool = Executors.newCachedThreadPool();

    public static void main(String[] args) throws Exception {
        try (var in = new FileInputStream(args.length > 0 ? args[0] : "agent.properties")) { cfg.load(in); }
        int delay = 2;
        while (true) {
            try { runOnce(); delay = 2; }
            catch (Exception e) { System.err.println("Connection failed: " + e.getMessage()); }
            System.out.println("Reconnecting in " + delay + "s");
            Thread.sleep(delay * 1000L);
            delay = Math.min(delay * 2, 60);
        }
    }

    static void runOnce() throws Exception {
        var closed = new CompletableFuture<Void>();
        var ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .header("X-Device-Token", cfg.getProperty("token").trim())
                .buildAsync(URI.create(cfg.getProperty("hub.url")), new Listener(closed))
                .get(10, TimeUnit.SECONDS);
        var heartbeat = Executors.newSingleThreadScheduledExecutor();
        heartbeat.scheduleAtFixedRate(() -> send(ws, Map.of("type", "heartbeat", "stats", stats())), 0, 15, TimeUnit.SECONDS);
        try { closed.get(); } finally { heartbeat.shutdownNow(); }
    }

    static class Listener implements WebSocket.Listener {
        final CompletableFuture<Void> closed;
        final StringBuilder buf = new StringBuilder();
        Listener(CompletableFuture<Void> closed) { this.closed = closed; }

        @Override public void onOpen(WebSocket ws) { System.out.println("Connected to hub"); ws.request(1); }
        @Override public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            buf.append(data);
            if (last) { String msg = buf.toString(); buf.setLength(0); pool.submit(() -> handle(ws, msg)); }
            ws.request(1);
            return null;
        }
        @Override public CompletionStage<?> onClose(WebSocket ws, int code, String reason) { closed.complete(null); return null; }
        @Override public void onError(WebSocket ws, Throwable t) { closed.complete(null); }
    }

    static void handle(WebSocket ws, String msg) {
        try {
            var m = om.readTree(msg);
            if (!"run".equals(m.path("type").asText())) return;
            long id = m.path("commandId").asLong();
            String name = m.path("name").asText();
            String script = m.path("script").asText("");
            boolean remote = Boolean.parseBoolean(cfg.getProperty("allow.remote", "false"));
            String cmd = (remote && !script.isBlank()) ? script : cfg.getProperty("command." + name);
            if (cmd == null) { send(ws, result(id, "FAILED", "Command not configured on this agent")); return; }

            send(ws, result(id, "RUNNING", ""));
            boolean win = System.getProperty("os.name").toLowerCase().contains("win");
            var p = new ProcessBuilder(win ? new String[]{"cmd", "/c", cmd} : new String[]{"sh", "-c", cmd})
                    .redirectErrorStream(true).start();
            var out = CompletableFuture.supplyAsync(() -> {
                try { return new String(p.getInputStream().readAllBytes()); } catch (Exception e) { return ""; }
            });
            if (!p.waitFor(60, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                send(ws, result(id, "FAILED", "Timed out after 60s"));
                return;
            }
            send(ws, result(id, p.exitValue() == 0 ? "SUCCESS" : "FAILED", out.get(5, TimeUnit.SECONDS)));
        } catch (Exception e) { System.err.println("handle error: " + e); }
    }

    static Map<String, Object> result(long id, String status, String output) {
        return Map.of("type", "result", "commandId", id, "status", status, "output", output);
    }

    static Map<String, Object> stats() {
        String host = "unknown";
        try { host = InetAddress.getLocalHost().getHostName(); } catch (Exception ignored) { }
        double load = ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage();
        long freeGb = new File("/").getUsableSpace() / (1024L * 1024 * 1024);
        return Map.of("host", host, "load", Math.round(load * 100) / 100.0, "freeDiskGb", freeGb, "os", System.getProperty("os.name"));
    }

    static synchronized void send(WebSocket ws, Object o) {   // WebSocket forbids overlapping sends
        try { ws.sendText(om.writeValueAsString(o), true).join(); } catch (Exception e) { System.err.println("send failed: " + e); }
    }
}
