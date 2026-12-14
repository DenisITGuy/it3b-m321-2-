# M321 — Chat-App (Klasse IT3b)

Lernprojekt zum Modul **M321 Verteilte Systeme / Microservices**. Eine verteilte Chat-Anwendung
aus `chat-service`, `batch-writer`, RabbitMQ, PostgreSQL, einer React-Oberfläche (`web-ui`) und
einem nginx-`gateway`, betrieben mit `docker compose` im internen Docker-Netzwerk `chat-net`.

## Schnellstart mit Docker

```bash
cp .env.example .env
docker compose up -d --build
```

Danach im Browser **http://localhost:8080** öffnen. Der `gateway` ist der einzige Dienst mit einem
Port auf dem Host; alle anderen laufen ausschliesslich im internen Docker-Netz `chat-net`.

Tests der Oberfläche (in `web-ui/`):

```bash
npm install
npm test
```

Tests im Wurzelverzeichnis (erfordern laufendes Docker für Testcontainers):

```bash
mvn clean test
```

## Stand

| Baustein | Technologie | Aufgabe | Stand |
|---|---|---|---|
| `chat-service` | Spring Boot 3, Java 21 | REST-API (`POST /messages`, `GET /messages`), Fanout-Publish, Live-Zustellung per SSE (`GET /stream?roomId=…`) inkl. `Last-Event-ID` | Umgesetzt (Bewertung 2) |
| `batch-writer` | Spring Boot 3, Java 21 | Einziger Schreiber in die Datenbank, bündelt Nachrichten aus `chat.persist` per Batch-INSERT, idempotent & ausfallsicher | Umgesetzt (Bewertung 1) |
| `rabbitmq` | RabbitMQ 3 | Fanout-Exchange `chat.messages`, Quorum-Queue `chat.persist`, `chat.dlq` und instanzeigene `chat.live.*`-Queues | Umgesetzt |
| `postgres` | PostgreSQL 16 | Speichert die Tabelle `message` mit Index `idx_message_room_time` (`db/01-schema.sql`) | Umgesetzt |
| `gateway` | nginx | Einziger Eingang (Port 8080): liefert `web-ui` aus, leitet `/api/…` und den SSE-Stream ohne Puffer an den `chat-service` weiter | Umgesetzt (Bewertung 3) |
| `web-ui` | React, Vite | Chat im Browser: Raumwahl, Verlauf, Senden, Live-Empfang mit Neuverbindung | Umgesetzt (Bewertung 3) |
| `keycloak` | Keycloak | Login (OIDC) | Noch offen (nicht Teil von Bewertung 1–3) |
| Desktop-UI | JavaFX | Zweiter Client | Noch offen (nicht Teil von Bewertung 1–3) |

## Dokumente

- [`PLANUNG.md`](PLANUNG.md) — Gesamtarchitektur, Nachrichtenfluss, Schreibpfad, Rückstau und Datenmodell.
- [`docs/spec-batch-writer.md`](docs/spec-batch-writer.md) — Spezifikation für den `batch-writer` (Bewertung 1).
- [`docs/plan-batch-writer.md`](docs/plan-batch-writer.md) — Umsetzungsplan für den `batch-writer` (Bewertung 1).
- [`docs/spec-live-zustellung.md`](docs/spec-live-zustellung.md) — Spezifikation für die Live-Zustellung im `chat-service` (Bewertung 2).
- [`docs/plan-live-zustellung.md`](docs/plan-live-zustellung.md) — Umsetzungsplan für die Live-Zustellung (Bewertung 2).
- [`docs/spec-chat-oberflaeche.md`](docs/spec-chat-oberflaeche.md) — Spezifikation für Chat-Oberfläche und Gateway (Bewertung 3).
- [`docs/plan-chat-oberflaeche.md`](docs/plan-chat-oberflaeche.md) — Umsetzungsplan für Chat-Oberfläche und Gateway (Bewertung 3).
- [`docs/design/2026-08-28-chat-app-architektur.html`](docs/design/2026-08-28-chat-app-architektur.html) — grafische Architekturdiagramme.
- [`CLAUDE.md`](CLAUDE.md) — Codestil-Regeln für dieses Projekt.
