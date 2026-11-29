package com.hub;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.*;
import java.net.http.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
public class Catalog {
    public record Body(Long deviceId, String name, String description, String script, String expectedOutput, Boolean viewerVisible, Boolean operatorCanRun) { }
    public record View(Long id, Long deviceId, String name, String description, String expectedOutput, boolean viewerVisible, boolean operatorCanRun, String script) { }
    public record Ask(String description, String os) { }
    public record Mac(String mac) { }

    private final Repos.Defs defs;
    private final Repos.Devices devices;
    private final ObjectMapper om;
    @Value("${hub.ai-key}") private String aiKey;
    @Value("${hub.ai-model}") private String aiModel;
    @Value("${hub.ai-url}") private String aiUrl;

    public Catalog(Repos.Defs defs, Repos.Devices devices, ObjectMapper om) { this.defs = defs; this.devices = devices; this.om = om; }

    private static boolean has(Authentication a, String role) {
        return a.getAuthorities().stream().anyMatch(x -> x.getAuthority().equals("ROLE_" + role));
    }
    private static void bad(String m) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }

    /** Viewers see only commands marked visible; only admins ever receive the command text. */
    @GetMapping("/catalog")
    public List<View> list(Authentication a) {
        boolean admin = has(a, "ADMIN"), viewer = has(a, "VIEWER");
        return defs.findAll().stream().filter(d -> admin || !viewer || d.viewerVisible)
                .map(d -> new View(d.id, d.deviceId, d.name, d.description, d.expectedOutput, d.viewerVisible, d.operatorCanRun, admin ? d.script : null)).toList();
    }

    @PostMapping("/catalog")
    public Domain.CmdDef create(@RequestBody Body b) { return defs.save(apply(new Domain.CmdDef(), b)); }

    @PutMapping("/catalog/{id}")
    public Domain.CmdDef update(@PathVariable Long id, @RequestBody Body b) {
        var d = defs.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return defs.save(apply(d, b));
    }

    @DeleteMapping("/catalog/{id}")
    public void delete(@PathVariable Long id) { defs.deleteById(id); }

    private Domain.CmdDef apply(Domain.CmdDef d, Body b) {
        if (b.name() == null || !b.name().matches("[A-Za-z0-9_-]{1,40}")) bad("Name must be 1-40 characters: letters, digits, - or _");
        if (b.description() == null || b.description().isBlank()) bad("Description is required: say what this command does");
        if (b.script() == null || b.script().isBlank()) bad("The command text is required");
        if (b.deviceId() == null || !devices.existsById(b.deviceId())) bad("Pick a device");
        defs.findByDeviceIdAndName(b.deviceId(), b.name()).filter(x -> !x.id.equals(d.id))
                .ifPresent(x -> bad("This device already has a command with that name"));
        d.deviceId = b.deviceId(); d.name = b.name(); d.description = b.description().trim(); d.script = b.script().trim();
        d.expectedOutput = b.expectedOutput() == null ? "" : b.expectedOutput();
        if (d.description.length() > 500) d.description = d.description.substring(0, 500);
        if (d.expectedOutput.length() > 2000) d.expectedOutput = d.expectedOutput.substring(0, 2000);
        d.viewerVisible = !Boolean.FALSE.equals(b.viewerVisible());
        d.operatorCanRun = !Boolean.FALSE.equals(b.operatorCanRun());
        return d;
    }

    /** The agent config file for one device, so nobody copies tokens by hand. */
    @GetMapping(value = "/devices/{id}/setup", produces = MediaType.TEXT_PLAIN_VALUE)
    public String setup(@PathVariable Long id, @RequestParam String url) {
        var d = devices.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return "hub.url=" + url + "\ntoken=" + d.token + "\nallow.remote=true\n";
    }

    @PutMapping("/devices/{id}/mac")
    public Domain.Device setMac(@PathVariable Long id, @RequestBody Mac b) {
        var d = devices.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        d.mac = b.mac();
        return devices.save(d);
    }

    /** Wake-on-LAN magic packet: 6 bytes of FF, then the MAC address 16 times, sent as a UDP broadcast. */
    @PostMapping("/devices/{id}/wake")
    public void wake(@PathVariable Long id) throws Exception {
        var d = devices.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        String hex = d.mac == null ? "" : d.mac.replaceAll("[^0-9A-Fa-f]", "");
        if (hex.length() != 12) bad("Set a valid MAC address for this device first");
        byte[] mac = HexFormat.of().parseHex(hex);
        byte[] pkt = new byte[6 + 16 * 6];
        Arrays.fill(pkt, 0, 6, (byte) 0xFF);
        for (int i = 0; i < 16; i++) System.arraycopy(mac, 0, pkt, 6 + i * 6, 6);
        try (var s = new DatagramSocket()) {
            s.setBroadcast(true);
            s.send(new DatagramPacket(pkt, pkt.length, InetAddress.getByName("255.255.255.255"), 9));
        }
    }

    /** AI only SUGGESTS. The admin reviews it in the form and must press Save. */
    @PostMapping("/catalog/suggest")
    public Map<String, String> suggest(@RequestBody Ask a) throws Exception {
        boolean local = aiUrl.contains("localhost") || aiUrl.contains("127.0.0.1");
        if (aiKey.isBlank() && !local) bad("AI is not set up. Set HUB_AI_KEY and restart the hub.");
        boolean win = a.os() == null || a.os().toLowerCase().contains("windows");
        String rules = win
                ? "Target: Windows Command Prompt (cmd.exe). The text is run as `cmd /c <command>`. Use only classic cmd tools such as dir, ipconfig, "
                  + "systeminfo, tasklist, netstat, ping, hostname, whoami, echo, type, findstr, vol, ver, shutdown. "
                  + "Do NOT use PowerShell cmdlets (Get-..., Set-..., Select-Object and similar) and do not start powershell.exe. Avoid wmic."
                : "Target: Linux bash, a single line, run as a normal user. Use common tools such as df, free, uptime, ps, ls, cat, ip, ping, uname.";
        String prompt = "You write ONE single-line command for a server admin dashboard. " + rules + " The admin wants: \"" + a.description()
                + "\". The command must be safe and non-destructive unless the admin clearly asks otherwise, and must never wait for input. "
                + "Reply with ONLY JSON: {\"name\":\"short_snake_case\",\"script\":\"the command\","
                + "\"description\":\"one or two plain sentences telling a non-technical person what this command does and what they will see. Describe the command itself, do not repeat or quote the admin's request\","
                + "\"expectedOutput\":\"a realistic example of what it prints\"}";
        for (int attempt = 0; attempt < 2; attempt++) {
            var j = ask(prompt);
            String script = j.path("script").asText();
            boolean powershell = win && (script.matches("(?is).*\\b(powershell|pwsh)\\b.*")
                    || script.matches("(?s).*\\b(Get|Set|New|Remove|Select|Where|Sort|Format|Invoke|Write|Out|Measure|Start|Stop|Restart)-[A-Za-z]+.*"));
                    if (!powershell) return Map.of("name", j.path("name").asText(), "script", script,
                    "description", j.path("description").asText(), "expectedOutput", j.path("expectedOutput").asText());
            prompt += " Your previous answer used PowerShell, which is not allowed here. Give a classic cmd.exe command instead.";
        }
        bad("The AI kept answering with PowerShell. Rephrase the description, or write the command yourself.");
        return null;
    }

    public record Explain(String script, String os) { }

    /** Writes the description and an example output for a command that was typed or edited by hand. */
    @PostMapping("/catalog/explain")
    public Map<String, String> explain(@RequestBody Explain a) throws Exception {
        boolean local = aiUrl.contains("localhost") || aiUrl.contains("127.0.0.1");
        if (aiKey.isBlank() && !local) bad("AI is not set up. Set HUB_AI_KEY and restart the hub.");
        if (a.script() == null || a.script().isBlank()) bad("Enter the command first");
        var j = ask("Explain this " + a.os() + " command for a dashboard. Command: " + a.script()
                + " Reply with ONLY JSON: {\"description\":\"one or two plain sentences telling a non-technical person what it does and what they will see\","
                + "\"expectedOutput\":\"a realistic example of what it prints\"}");
        return Map.of("description", j.path("description").asText(), "expectedOutput", j.path("expectedOutput").asText());
    }

    private com.fasterxml.jackson.databind.JsonNode ask(String prompt) throws Exception {
        String body = om.writeValueAsString(Map.of("model", aiModel, "temperature", 0,
                "messages", List.of(Map.of("role", "user", "content", prompt))));
        var rb = HttpRequest.newBuilder(URI.create(aiUrl + "/chat/completions"))
                .timeout(java.time.Duration.ofSeconds(40)).header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (!aiKey.isBlank()) rb.header("Authorization", "Bearer " + aiKey);
        var res = HttpClient.newHttpClient().send(rb.build(), HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) bad("AI request failed (" + res.statusCode() + "): " + res.body().substring(0, Math.min(200, res.body().length())));
        String text = om.readTree(res.body()).path("choices").path(0).path("message").path("content").asText();
        int s = text.indexOf('{'), e = text.lastIndexOf('}');
        if (s < 0 || e < s) bad("The AI answered in an unexpected format. Try again.");
        return om.readTree(text.substring(s, e + 1));
    }
}