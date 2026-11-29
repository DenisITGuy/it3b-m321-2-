# Spezifikation: Live-Zustellung im `chat-service` (Bewertung 2)

## 1. Vertrag

### Eingang am Fanout-Exchange (`chat.messages`)
Der `chat-service` publiziert jede über `POST /messages` empfangene Nachricht auf den dauerhaften Fanout-Exchange `chat.messages`. Das JSON-Format ist identisch zu `chat.persist`:

```json
{
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "roomId": "room-a",
  "sender": "alice",
  "text": "Hallo live!",
  "sentAt": "2026-10-30T10:00:00.123456Z"
}
```

### Ausgang am SSE-Endpunkt (`GET /stream?roomId=…`)
- **Pfad:** `GET /stream?roomId=<roomId>` (zusätzlich unter `/api/stream` erreichbar)
- **Content-Type:** `text/event-stream`
- **Optionaler Header:** `Last-Event-ID: <UUID>` zum Nachladen verpasster Nachrichten nach einem Verbindungsabbruch.
- **Format pro Ereignis:**
  ```text
  id:550e8400-e29b-41d4-a716-446655440000
  data:{"id":"550e8400-e29b-41d4-a716-446655440000","roomId":"room-a","sender":"alice","text":"Hallo live!","sentAt":"2026-10-30T10:00:00.123456Z"}
  ```
- Direkt nach dem Verbindungsaufbau sendet der Server einen SSE-Kommentar (`:connected`), damit der HTTP-Header `200 OK` / `Content-Type: text/event-stream` sofort beim Client ankommt.

---

## 2. Queues, Lebensdauer und Grenzen

| Eigenschaft | Wert | Begründung |
|---|---|---|
| **Name** | `chat.live.<8-stellige-UUID>` | Jede `chat-service`-Instanz erzeugt beim Start ihren eigenen eindeutigen Namen; mehrere Instanzen stören sich nicht. |
| **Binding** | an Fanout-Exchange `chat.messages` | Jede Instanz erhält eine vollständige Kopie aller Nachrichten — unabhängig davon, welche Instanz das `POST /messages` verarbeitet hat. |
| **Lebensdauer** | `durable=false`, `exclusive=false`, `autoDelete=true` | Beim Beenden einer Instanz (`--scale chat-service=1`) schliesst Spring die AMQP-Verbindung sauber; RabbitMQ löscht die Queue sofort (weit unter 30 s). `chat.persist` und `chat.dlq` bleiben unberührt. |
| **Obergrenze (`x-max-length`)** | `950` (`LIVE_QUEUE_MAX_LENGTH`) | Zusammen mit `LIVE_QUEUE_PREFETCH=50` gilt `messages_ready (<= 950) + messages_unacknowledged (<= 50) <= 1000`. Die Queue hält auch bei pausierter Instanz (S6) niemals mehr als 1000 Nachrichten. |
| **Überlaufverhalten (`x-overflow`)** | `drop-head` | Bei voller Queue werden die ältesten Live-Nachrichten verworfen. Veraltete Live-Daten sind wertlos; der Verlauf bleibt vollständig in `chat.persist` / PostgreSQL. |
| **Nachrichten-TTL (`x-message-ttl`)** | `30000` ms (`LIVE_QUEUE_TTL_MS`) | Nachrichten älter als 30 s verfallen automatisch in der Live-Queue. |
| **Consumer-Konkurrenz** | `1` Thread pro Instanz | Garantiert, dass Nachrichten eines Absenders in exakter Sendereihenfolge zugestellt werden. |

---

## 3. Verhalten im Normalfall und in allen Szenarien (S1–S8)

- **S3 (Zwei Instanzen, Raum-Filterung):** Beide Instanzen hängen mit je einer eigenen `chat.live.*`-Queue am Fanout-Exchange. `StreamBroker` hält die offenen `ClientSubscription`-Objekte pro `roomId` in einer `ConcurrentHashMap`. Eine Nachricht wird nur an Clients ihrer eigenen `roomId` ausgeliefert — Clients in Raum B erhalten nichts.
- **S4 (Herunterskalieren 2 → 1):** `StreamBroker.shutdown()` (`@PreDestroy`) schliesst offene SSE-Emitter sauber, sodass Spring Boot binnen Sekunden herunterfährt, die AMQP-Verbindung trennt und RabbitMQ die `autoDelete`-Queue sofort entfernt.
- **S5 (Entkopplung von DB und `batch-writer`):** `POST /messages` und die Live-Zustellung greifen nicht auf PostgreSQL zu. Auch wenn `batch-writer` und `postgres` gestoppt sind, kommen alle Nachrichten in unter 5 s beim SSE-Client an und warten parallel dauerhaft in `chat.persist` auf den Neustart.
- **S6 (Pausierte Instanz / Rückstau):** Ist Instanz 2 mit `docker compose pause` angehalten, begrenzen `x-max-length=950`, `x-overflow=drop-head` und `prefetch=50` ihre Queue dauerhaft auf maximal 1000 Nachrichten. Instanz 1 liefert alle 5000 Nachrichten ungestört aus. Nach `docker compose unpause` verarbeitet Instanz 2 neue Nachrichten wieder normal.
- **S7 (Neuverbindung mit `Last-Event-ID`):**
  1. Neue `ClientSubscription` wird im Replay-Modus (`replaying=true`) registriert, **bevor** abgefragt wird — parallel eintreffende Live-Nachrichten werden gepuffert.
  2. Fehlende Nachrichten nach `Last-Event-ID` werden aus PostgreSQL (`MessageRepository.findAfter`) **und** dem begrenzten In-Memory-Ringpuffer (`RecentMessageBuffer`, Grösse `LIVE_RECENT_BUFFER_SIZE=1000`) zusammengeführt, per ID dedupliziert (Anker-ID entfernt) und streng chronologisch (`sent_at ASC, id ASC`) sortiert.
  3. `finishReplayAndFlush(...)` sendet erst die fehlenden Nachrichten, dann allfällige gepufferte Live-Nachrichten ohne Duplikate und schaltet nahtlos auf Live-Betrieb um.
- **S8 (Code-Qualität):** Strikte Einhaltung von `CLAUDE.md` — keine Java Streams, Javadoc über jeder Klasse und Methode, `.env` nicht im Repo.

---

## 4. Messbare Abnahmekriterien

- **S1:** `mvn clean test` im Wurzelverzeichnis → grün in einem Lauf inkl. Zwei-Instanzen-Test (S3) und Neuverbindungs-Test (S7) mit echtem RabbitMQ.
- **S2:** `cp .env.example .env && docker compose up -d --build` → alle Dienste laufen, kein Dienst veröffentlicht einen Host-Port.
- **S3:** `docker compose up -d --scale chat-service=2`, je 1 SSE-Client in Raum A an beiden Instanzen, 1 SSE-Client in Raum B, je 200 Nachrichten über jede Instanz → beide Raum-A-Clients erhalten alle 400 (genau einmal, Absender-Reihenfolge erhalten), Raum B erhält 0.
- **S4:** `docker compose up -d --scale chat-service=1` → vorher 2 `chat.live.*`-Queues mit je 1 Consumer, nach ≤ 30 s nur noch 1; `chat.persist` und `chat.dlq` bleiben erhalten.
- **S5:** `docker compose stop batch-writer postgres`, 100 Nachrichten senden → alle 100 in ≤ 5 s beim SSE-Client; nach `docker compose start postgres batch-writer` stehen alle 100 in `message`.
- **S6:** Eine von zwei `chat-service`-Instanzen mit `docker compose pause` anhalten, 5000 Nachrichten senden → `rabbitmqctl list_queues name messages` der pausierten Instanz bleibt `<= 1000`, Client an anderer Instanz erhält alle 5000; nach `docker compose unpause` stellt die fortgesetzte Instanz neue Nachrichten wieder zu.
- **S7:** SSE-Client trennt nach 1 Nachricht, 50 Nachrichten senden, nach 10 s Neuverbindung mit `Last-Event-ID` → exakt die 50 fehlenden Nachrichten in Reihenfolge, keine doppelt, danach wieder live.
- **S8:** Prüfung von `chat-service/`: keine Streams, Javadoc über jeder Klasse und Methode, `.env` nicht im Repo.
