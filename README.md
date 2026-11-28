# Command and Alert Hub

A self-hosted control plane for remote machines: **monitor devices, run whitelisted commands, and route alerts**, from a phone or browser, over the internet, with role-based access.

Built with **Spring Boot 3, Spring Security (JWT), WebSocket, SSE, PostgreSQL, Next.js (PWA) and Docker**.
Evolved from a Jakarta EE / RMI-IIOP proof of concept ([Remote-Messenger](https://github.com/Maharshi275/Remote-Messenger)).

## Why it exists
Giving someone SSH access just to restart a service is too much trust. This hub gives each person exactly the buttons their role allows, and logs who pressed what.

## Architecture
```mermaid
flowchart LR
  A[Agent on device] -- outbound WSS --> C[Caddy: HTTPS]
  U[Browser / installed PWA] -- HTTPS + SSE --> C
  C --> B[Spring Boot hub]
  C --> D[Next.js dashboard]
  B --> P[(PostgreSQL)]
  S[Any script / cron] -- POST /api/ingest --> C
```

## Key design decisions
- **Agents connect outbound** over WebSocket, so devices behind NAT or a home router need no open ports or VPN.
- **Defense in depth for commands:** a command runs only if it is whitelisted on the hub for that device *and* mapped in the agent's local config. No free-form shell; 60s timeout; output truncated.
- **Roles:** `ADMIN` (everything), `OPERATOR` (run commands), `VIEWER` (read-only), enforced server-side with Spring Security, not just hidden in the UI.
- **Stateless JWT auth**, BCrypt passwords, per-device tokens, audit trail of who ran which command.
- **Command lifecycle** `QUEUED -> DELIVERED -> RUNNING -> SUCCESS/FAILED`, streamed live to the dashboard via SSE. Commands for offline devices queue and are delivered on reconnect.
- **Alerts:** failed commands and offline devices raise events; WARN/ERROR can be forwarded to a Slack/Discord-compatible webhook.

## Roles at a glance
| | Viewer | Operator | Admin |
|---|:-:|:-:|:-:|
| See devices, commands, alerts | yes | yes | yes |
| Run whitelisted commands | | yes | yes |
| Register/remove devices, manage users | | | yes |

## Run locally
```bash
cd backend   && mvn spring-boot:run          # http://localhost:8080  (admin / admin123 in dev only)
cd dashboard && npm install && npm run dev   # http://localhost:3000
```
Sign in, register a device, copy the token into `agent/agent.properties`, then `cd agent && mvn -q compile exec:java`.

## Deploy on a VPS (HTTPS, internet-accessible)
1. Point a DNS A record (e.g. `hub.yourdomain.com`) at the VPS. Open ports 80 and 443.
2. Install Docker, clone this repo, then `cp .env.example .env` and set strong values.
3. `docker compose up -d --build` (Caddy obtains the TLS certificate automatically).
4. Sign in as `admin` with `HUB_ADMIN_PASSWORD`, create users, register devices.
5. On each device set `hub.url=wss://hub.yourdomain.com/agent` and its token in `agent.properties`.

The dashboard is an installable **PWA**: open it on your phone and choose "Add to Home Screen".

## Send an alert from any script
```bash
curl -X POST https://hub.yourdomain.com/api/ingest -H "X-Device-Token: <token>" \
  -H "Content-Type: application/json" -d '{"severity":"ERROR","message":"backup failed"}'
```

## Roadmap
Web Push notifications, scheduled commands, token hashing at rest, rate limiting on login, 2FA.
