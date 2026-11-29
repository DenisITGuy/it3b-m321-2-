# Umsetzungsplan: `batch-writer` (Bewertung 1)

Jeder Schritt ist klein, baut auf dem vorherigen auf, wird sofort getestet und ergibt ein abgeschlossenes Arbeitspaket.

## Schritt 1: Eltern-POM, Datenbankschema und Docker-Compose-Grundgerüst
- **Warum zuerst:** Beide Dienste (`chat-service` und `batch-writer`) müssen über ein gemeinsames `mvn clean test` im Wurzelverzeichnis baubar sein und im internen Netz `chat-net` ohne veröffentlichte Ports starten.
- **Aufgaben:** Root-`pom.xml`, `.env.example`, `.gitignore` (`.env` ausschliessen), `db/01-schema.sql`, `docker-compose.yml`.
- **Test:** `docker compose config` prüft die Compose-Datei; `docker compose ps` bestätigt, dass keine Host-Ports veröffentlicht sind.

## Schritt 2: `batch-writer`-Modul und RabbitMQ-Topologie (`chat.persist`, `chat.dlq`)
- **Warum an dieser Stelle:** Bevor Nachrichten geschrieben werden können, müssen die Quorum-Queue `chat.persist`, die Dead-Letter-Queue `chat.dlq` und die Batch-Listener-Factory (`batchSize=500`, `prefetch=500`, `receiveTimeout=200ms`, manuelles `ACK`) sauber deklariert sein.
- **Aufgaben:** `batch-writer/pom.xml`, `batch-writer/Dockerfile`, `BatchWriterApplication.java`, `RabbitConfiguration.java`, `application.yml`.
- **Test:** Spring-Boot-Kontext startet gegen RabbitMQ und PostgreSQL (Testcontainers) und deklariert `chat.messages`, `chat.persist` und `chat.dlq`.

## Schritt 3: Idempotentes Batch-Repository (`MessageBatchRepository`)
- **Warum an dieser Stelle:** Die eigentliche Datenbank-Schreiblogik (`INSERT ... ON CONFLICT (id) DO NOTHING`, nach `id` sortiert, `@Transactional`, `reWriteBatchedInserts=true`) soll isoliert stehen, bevor der Listener sie aufruft.
- **Aufgaben:** `ChatMessage.java`, `MessageBatchRepository.java` mit `saveBatch(...)` und `saveSingle(...)`.
- **Test:** Integrationstest schreibt 200 Nachrichten gebündelt und verifiziert Idempotenz bei doppelter ID.

## Schritt 4: Batch-Listener mit manuellem ACK, Duplikat-Schutz und DB-Retry (`BatchMessageListener`)
- **Warum an dieser Stelle:** Verbindet RabbitMQ-Pakete mit dem Repository, parst rohes JSON direkt via `ObjectMapper` (S5 ohne `__TypeId__`), leitet Giftnachrichten an `chat.dlq` weiter und wiederholt bei temporärem DB-Ausfall (S7) mit Backoff.
- **Aufgaben:** `BatchMessageListener.java`.
- **Test:** `BatchWriterIntegrationTest` prüft Batch-Schreiben, Duplikat ohne `__TypeId__` (S5), temporären Postgres-Ausfall per Container-Pause (S7) und Giftnachricht in `chat.dlq`.

## Schritt 5: Gesamttest aller acht Bewertung-1-Szenarien (S1–S8) im Docker-Stack
- **Warum zuletzt:** Erst im vollständigen Stack mit `chat-service`, `batch-writer`, `rabbitmq` und `postgres` lassen sich Skalierung (`--scale batch-writer=2`), Transaktionszahl (S4) und ein echter `postgres`-Stopp (S7) realitätsnah messen.
- **Aufgaben:** `README.md` aktualisieren, S1–S8 in Reihenfolge ohne Aufräumen dazwischen ausführen.
- **Test:** Alle 8 Szenarien (S1–S8) bestehen.
