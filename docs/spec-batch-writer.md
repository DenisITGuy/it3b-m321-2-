# Spezifikation: `batch-writer` (Bewertung 1)

## 1. Zweck und Abgrenzung

### Was der Dienst tut
Der `batch-writer` ist der **einzige Dienst**, der Chat-Nachrichten dauerhaft in die PostgreSQL-Tabelle `message` schreibt. Er liest eingehende Nachrichten gebündelt aus der RabbitMQ-Queue `chat.persist`, schreibt sie in einem einzigen `Batch-INSERT` innerhalb genau einer Datenbank-Transaktion und bestätigt sie erst nach erfolgreichem Commit per manuellem `ACK`.

### Was der Dienst bewusst nicht tut
- Kein HTTP-/REST-Webserver und kein veröffentlichter Port (`spring.main.web-application-type=none`).
- Kein Lesen des Chat-Verlaufs (Aufgabe von `chat-service`).
- Keine Raumverwaltung, keine Mitgliedschaften, kein Keycloak, kein `web-gateway`, kein `load-generator`.

---

## 2. Vertrag (Queue-Format)

Der `chat-service` (`MessageService.sendMessage` / `Message.java`) publiziert jede angenommene Nachricht auf den Fanout-Exchange `chat.messages`, der an `chat.persist` gebunden ist. Eine Nachricht im Body von `chat.persist` hat folgendes JSON-Format mit `content_type: application/json`:

```json
{
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "roomId": "11111111-1111-1111-1111-111111111111",
  "sender": "lernende1",
  "text": "Hallo zusammen",
  "sentAt": "2026-10-01T10:00:00.123456Z"
}
```

- **`id`** (UUID, Pflicht): vom `chat-service` vergeben — Primärschlüssel in PostgreSQL und Grundlage für Idempotenz.
- **`roomId`** (String, Pflicht): Raum-Kennung (UUID oder Raumname).
- **`sender`** (String, Pflicht): Absendername.
- **`text`** (String, Pflicht): nicht-leerer Nachrichtentext.
- **`sentAt`** (ISO-8601 `Instant`, Pflicht): Sendezeitpunkt vom `chat-service`.
- **Unabhängigkeit von Spring-Headern**: `BatchMessageListener` liest `List<org.springframework.amqp.core.Message>` und parst `rawMessage.getBody()` direkt mit `ObjectMapper`. Dadurch werden Nachrichten auch dann verarbeitet, wenn ausschliesslich `content_type: application/json` gesetzt ist (ohne `__TypeId__`).

---

## 3. Verhalten im Normalfall und in allen Fehlerfällen

| Fall | Verhalten | Begründung |
|---|---|---|
| **Normalfall (S3)** | Consumer sammelt bis zu `BATCH_SIZE` (500) Nachrichten oder maximal `BATCH_RECEIVE_TIMEOUT_MS` (200 ms), schreibt sie in einer Transaktion via `JdbcTemplate.batchUpdate` (`reWriteBatchedInserts=true`) und bestätigt danach jede Nachricht per manuellem `basicAck`. | Reduziert Datenbank-Roundtrips und Commits um bis zu Faktor 500; durch das 200-ms-Limit bleibt bei geringer Last nichts liegen. |
| **Rückstau bei gestopptem Dienst (S4)** | `chat.persist` ist dauerhaft (`durable=true`, Quorum-Queue) und schon vom `chat-service` an `chat.messages` gebunden. Nach dem Start liest der `batch-writer` mit `BATCH_PREFETCH_COUNT=500` in grossen Paketen (1000 Nachrichten = ~2 Transaktionen, deutlich unter 100). | `prefetch >= batchSize` verhindert, dass der Consumer vor Erreichen der Paketgrösse ins Zeitlimit läuft. |
| **Duplikat (S5)** | `INSERT INTO message (...) VALUES (?, ?, ?, ?, ?) ON CONFLICT (id) DO NOTHING`. Beide Zustellungen werden nach dem Commit per `ACK` bestätigt; nichts landet in `chat.dlq`. | At-least-once-Zustellung erfordert Idempotenz; da `id` vom `chat-service` stammt, bleibt der Primärschlüssel eindeutig. |
| **Zwei Instanzen (S6)** | Beide Instanzen konsumieren als Competing Consumers ohne `exclusive` von `chat.persist`. Vor `batchUpdate` wird jedes Paket nach `id` sortiert. | Verhindert PostgreSQL-Deadlocks bei parallelen Schreibzugriffen mit überlappenden IDs; `ON CONFLICT DO NOTHING` schliesst Duplikate aus. |
| **Datenbankausfall (S7)** | Bei `DataAccessException` oder `TransactionException` (z. B. `CannotCreateTransactionException`, wenn `postgres` 15 s gestoppt ist) wiederholt der Listener `saveBatch` mit Pause (`BATCH_DB_RETRY_DELAY_MS=2000`, bis zu `BATCH_DB_RETRY_ATTEMPTS=30`, also 60 s). Sobald PostgreSQL zurück ist, schreibt der nächste Versuch das ganze Paket in `message` und sendet `ACK`. Bei Abbruch/Erschöpfung folgt `basicNack(requeue=true)`. | Kein Datenverlust, nichts landet fälschlich in `chat.dlq`, und der Dienst erholt sich ohne manuellen Neustart. |
| **Giftnachricht** | Ungültiges JSON oder fehlendes Pflichtfeld wird sofort mit `basicNack(requeue=false)` abgewiesen → RabbitMQ verschiebt die Nachricht über `x-dead-letter-routing-key: chat.dlq` in `chat.dlq`. Bei `DataIntegrityViolationException` innerhalb eines Pakets greift ein Einzel-Fallback (`saveSingle`), sodass gültige Zeilen gespeichert werden. | Eine kaputte Nachricht blockiert weder das restliche Paket noch die Queue. |

---

## 4. Datenmodell und Konfiguration

### Schema (`db/01-schema.sql`)
Das Schema wird beim ersten Start des PostgreSQL-Containers über `/docker-entrypoint-initdb.d/01-schema.sql` angelegt:

- Tabelle **`message`**:
  - `id UUID PRIMARY KEY`
  - `room_id VARCHAR(100) NOT NULL`
  - `sender VARCHAR(100) NOT NULL`
  - `text TEXT NOT NULL`
  - `sent_at TIMESTAMPTZ NOT NULL`
- Index **`idx_message_room_time`** auf `(room_id, sent_at ASC, id ASC)` für schnelles Lesen und Nachladen nach Raum und Zeit.

### Umgebungsvariablen (`.env.example`)
| Variable | Standardwert | Zweck |
|---|---|---|
| `POSTGRES_DB` | `chat` | Name der PostgreSQL-Datenbank |
| `POSTGRES_USER` | `chat` | Datenbank-Benutzer |
| `POSTGRES_PASSWORD` | `chat` | Datenbank-Passwort |
| `RABBITMQ_USER` | `chat` | RabbitMQ-Benutzer |
| `RABBITMQ_PASSWORD` | `chat` | RabbitMQ-Passwort |
| `BATCH_SIZE` | `500` | Maximale Anzahl Nachrichten pro DB-Paket |
| `BATCH_RECEIVE_TIMEOUT_MS` | `200` | Maximale Sammelzeit in Millisekunden |
| `BATCH_PREFETCH_COUNT` | `500` | RabbitMQ-Prefetch (`>= BATCH_SIZE`) |
| `BATCH_DB_RETRY_ATTEMPTS` | `30` | Anzahl DB-Wiederholungen bei Ausfall |
| `BATCH_DB_RETRY_DELAY_MS` | `2000` | Wartezeit zwischen DB-Wiederholungen (ms) |
| `PERSIST_DELIVERY_LIMIT` | `5` | `x-delivery-limit` der Quorum-Queue `chat.persist` |

---

## 5. Messbare Abnahmekriterien

- **S1**: `mvn clean test` im Wurzelverzeichnis → Exit-Code 0, alle Tests inkl. Duplikat (S5) und Ausfall (S7) grün.
- **S2**: `cp .env.example .env && docker compose up -d --build` → `docker compose ps` zeigt alle Dienste `Up`, `docker compose ps --format "{{.Name}} {{.Ports}}"` zeigt keine veröffentlichten Host-Ports (`0.0.0.0:`).
- **S3**: 1000× `POST /messages` → nach ≤ 60 s liefert `docker compose exec -T postgres psql -U $POSTGRES_USER -d $POSTGRES_DB -tAc "SELECT count(*) FROM message;"` den Wert `1000`, `rabbitmqctl list_queues name messages` zeigt `chat.persist 0`.
- **S4**: `docker compose stop batch-writer`, 1000× `POST /messages`, `xact_commit` vor/nach `docker compose start batch-writer` messen → alle 1000 Zeilen da, Delta `xact_commit <= 100`.
- **S5**: Identisches JSON zweimal direkt per AMQP (`content_type: application/json`) in `chat.persist` legen → `SELECT count(*) FROM message WHERE id = '...'` = `1`, `chat.dlq` = `0`.
- **S6**: `docker compose up -d --scale batch-writer=2` → `rabbitmqctl list_queues name consumers` zeigt `chat.persist 2`; 1000 Nachrichten → alle 1000 da, keine doppelt.
- **S7**: `docker compose stop postgres`, 300 Nachrichten senden, nach 15 s `docker compose start postgres` → nach ≤ 90 s alle 300 in `message`, `batch-writer` läuft ohne Neustart.
- **S8**: Prüfung von `batch-writer/`: keine `.stream()` / `java.util.stream`, Javadoc über jeder Klasse und Methode, `.env` nicht im Git-Repository.
