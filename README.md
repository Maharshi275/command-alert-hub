# Command and Alert Hub

A small control panel for the computers you look after. You open a web page (or the installed app on your phone), see which machines are online, and run pre-written commands on them with one tap. Scripts and machines can also send alerts back to the same page.

I built it because I wanted to restart a service on a machine without handing someone the keys to the whole computer. Here, each person only gets the buttons their role allows, and every command is logged with the name of whoever pressed it.

It started as a Java EE / RMI proof of concept called [Remote-Messenger](https://github.com/Maharshi275/Remote-Messenger). That version only worked on one network and had no users, so I rebuilt it on Spring Boot and Next.js and added the parts that make it usable.

<p align="center">
  <img src="docs/dashboard.png" alt="Dashboard on desktop" width="640">
  &nbsp;&nbsp;
  <img src="docs/mobile.png" alt="Dashboard on a phone" height="460">
</p>

## What it does

- Shows every registered computer with its online status, load and free disk space.
- Runs commands on a chosen computer. Each command has a name, a plain description, the real command text, and an example of the output you should expect. Hover over a command (or tap it on a phone) to read what it does and what output to expect before you press Run.
- Shows each run moving through Queued, Delivered, Running and Succeeded or Failed, live, with the output underneath.
- Queues commands for computers that are offline and sends them when the computer reconnects.
- Has three roles. Admins control everything. Operators can run commands the admin has enabled for them. Viewers can only see the commands the admin has chosen to show them.
- Lets admins add, edit and delete users, devices and commands from the page itself. Nobody edits config files to add a command.
- Signs a user out when their account is deleted, or when the same account logs in somewhere else.
- Accepts alerts from any script with a single `curl` call, and can forward warnings and errors to a Slack or Discord style webhook.
- Can draft a command from a plain request using a free AI provider, and writes the description and example output for it. This is optional, and an admin always reviews and saves the result.
- Installs on a phone as an app (it is a PWA).

## How it fits together

```mermaid
flowchart LR
  A[Agent on each computer] -- outbound WebSocket --> H[Spring Boot hub]
  B[Browser or phone app] -- HTTPS and live updates --> H
  H --> D[(Database)]
  S[Any script] -- POST /api/ingest --> H
```

There are three programs:

- **Hub** (`backend/`): the Spring Boot server. It holds users, devices, commands and history, and talks to the agents.
- **Agent** (`agent/`): a small Java program you run on each computer you want to control. It connects out to the hub, so you do not need to open any ports or set up a VPN on that computer.
- **Dashboard** (`dashboard/`): the Next.js web app.

When you press Run, the hub checks that your role allows it, saves the command as Queued, and sends the command text to the agent if it is online. The agent runs it, reports back that it started, then reports the result. Each of those steps shows up in your browser as it happens, using server-sent events.

## Roles

| | Viewer | Operator | Admin |
|---|:-:|:-:|:-:|
| See devices, history and alerts | yes | yes | yes |
| See commands | only ones marked visible | yes | yes |
| Run commands | no | only ones enabled for operators | all |
| Add or edit commands, devices, users | no | no | yes |

These are enforced on the server. Hiding a button in the page is only a convenience, so a viewer who calls the API directly still gets refused.

## Running it on your own machine

You need Java 17, Maven and Node.js 18 or newer.

```bash
# terminal 1: the hub
cd backend
mvn spring-boot:run

# terminal 2: the dashboard
cd dashboard
npm install
npm run dev
```

Open http://localhost:3000 and sign in as `admin` with the password `admin123`. That default only exists so you can get started locally. Set `HUB_ADMIN_PASSWORD` before you first run it anywhere other than your own laptop.

Locally the hub keeps its data in an H2 file database in `~/command-hub-data`, so your users and history survive restarts and do not depend on which folder you started the hub from. Delete that folder if you want a clean slate.

### Adding a computer

1. In the dashboard, open Devices and register a new one. The browser downloads an `agent.properties` file with the hub address and that device's token already filled in.
2. Copy that file into the `agent/` folder on the computer you want to control.
3. On that computer run `mvn -q compile exec:java` inside `agent/`. The device turns green in the dashboard.

To have the agent start on its own when you log in on Windows, put a shortcut to a small `.bat` file that runs that command into the folder you get from `Win+R` then `shell:startup`.

### Adding a command

Open a device and click Add command. The form has two steps.

1. Optionally describe what you want in plain words and click Generate with AI. The request is only used to get a command. It is not saved.
2. Review the name, the command, the description and the example output. The description is written by the AI from the command itself, and you can edit anything. If you change the command by hand, "Rewrite description from the command" refreshes the description.

Then choose whether viewers can see it and whether operators can run it, and save. It works immediately, and neither the agent nor the hub needs a restart. Free models do get things wrong, so read the command before you save it.

## Restart, shutdown and wake

There is no special code for power control. These are ordinary commands you add yourself, which keeps them under the same role rules as everything else.

| Action | Windows command | Notes |
|---|---|---|
| Shut down | `shutdown /s /t 10` | Ten second delay so the result can reach the hub |
| Restart | `shutdown /r /t 10` | The agent stops with the computer, so start it on login |
| Lock | `rundll32.exe user32.dll,LockWorkStation` | |

On Linux, `shutdown` normally needs root, so either run the agent with the right permissions or allow that one command through `sudoers`.

Turning a computer on is different. A computer that is off cannot run the agent, so the hub uses Wake-on-LAN instead. Set the device's MAC address, then use the Wake button. This only works if Wake-on-LAN is switched on in that computer's BIOS and network adapter settings, and if the hub is on the same local network. A hub running in the cloud cannot wake a computer in your house.

## Optional: AI command suggestions

The hub talks to any provider that uses the OpenAI chat format, so you can use a free one. Set three environment variables before starting the hub:

| Variable | Example |
|---|---|
| `HUB_AI_URL` | `https://api.groq.com/openai/v1` |
| `HUB_AI_KEY` | your key from the provider (not needed for a local Ollama) |
| `HUB_AI_MODEL` | `openai/gpt-oss-120b` |

Free limits and model names change, and providers retire models without much warning. If a request fails with a 404, ask the provider for its current model list. Keep the key out of the properties file and set it in your terminal instead. The text you type in the description box is sent to that provider, so keep passwords and private details out of it.

## Sending alerts from a script

Every device has a token. Any script can use it to raise an alert:

```bash
curl -X POST http://localhost:8080/api/ingest \
  -H "X-Device-Token: YOUR_DEVICE_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"severity":"ERROR","message":"nightly backup failed"}'
```

Alerts show up on the Alerts page. Set `HUB_WEBHOOK_URL` and warnings and errors are forwarded there as well.

## Putting it on a server

There is a `docker-compose.yml` that starts PostgreSQL, the hub, the dashboard and Caddy, which fetches an HTTPS certificate for your domain on its own.

```bash
cp .env.example .env     # fill in DOMAIN, DB_PASSWORD, HUB_JWT_SECRET, HUB_ADMIN_PASSWORD
docker compose up -d --build
```

Point a DNS record at the server first and open ports 80 and 443. On each computer, set `hub.url` in `agent.properties` to `wss://your-domain/agent`.

For a free demo you can run the dashboard on Vercel, the hub on Render and the database on Neon. Two things matter there. Render's free web service sleeps after 15 minutes without traffic, but an agent's heartbeat counts as traffic, so one connected agent keeps it awake. Neon's free database also sleeps, so the hub keeps heartbeats in memory instead of writing them to the database. Set `HUB_CORS_ORIGIN` to your dashboard's address.

| Variable | What it does |
|---|---|
| `HUB_JWT_SECRET` | Signs login tokens. Use a long random string. |
| `HUB_ADMIN_PASSWORD` | Password for the first `admin` account |
| `HUB_CORS_ORIGIN` | Address the dashboard is served from |
| `SPRING_DATASOURCE_URL`, `_USERNAME`, `_PASSWORD` | Database connection |
| `HUB_WEBHOOK_URL` | Where to forward warnings and errors |
| `HUB_AI_URL`, `HUB_AI_KEY`, `HUB_AI_MODEL` | Optional AI suggestions |

## Security, and where it is thin

Sending command text from the hub means that whoever controls an admin account can run anything on every connected computer. I did not want to hide that, so here is what I did about it and what is still open.

- Only admins can create or edit commands. Operators and viewers can only run or see what an admin has set up.
- The agent only runs remote command text if its `agent.properties` contains `allow.remote=true`, so the owner of a computer has to opt in. Remove that line and the agent ignores the hub.
- Run the agent as a normal user, not as an administrator or root.
- Passwords are hashed with BCrypt, logins use signed JWTs that last 12 hours, and each computer has its own token.
- Device tokens are stored in plain text in the database right now. They should be hashed.
- There is no rate limiting on the login endpoint and no two-factor login yet.

Do not put this on the open internet with the default admin password or without HTTPS.

## Project layout

```
backend/     Spring Boot hub (auth, devices, command catalog, WebSocket, live updates)
agent/       Java agent that runs on each computer
dashboard/   Next.js web app and PWA
Caddyfile, docker-compose.yml, .env.example
```

## Tests

There are a few login and access tests in `backend/src/test`. Run them with `mvn test` inside `backend/`. They do not cover the command flow yet, which is the first thing I would add.

## What I would do next

- Web Push notifications, so alerts reach the phone when the app is closed
- Scheduled commands, such as a nightly backup
- Hashed device tokens and login rate limiting
- Tests for the command lifecycle and the role rules
- A command history page with search and filters
