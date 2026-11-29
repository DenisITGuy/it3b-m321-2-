# Umsetzungsplan: Live-Zustellung im `chat-service` (Bewertung 2)

Jeder Schritt nennt das Ziel, die Begründung der Reihenfolge, den Auftrag an die KI im Wortlaut, den zugehörigen Test sowie die Prüfnotiz nach dem Review.

## Schritt 1: RabbitMQ-Topologie mit instanzeigener Live-Queue (`RabbitConfiguration`)
- **Ziel:** Jede `chat-service`-Instanz legt eine eigene, flüchtige `autoDelete`-Queue `chat.live.<id>` am Fanout-Exchange `chat.messages` an und begrenzt sie auf `x-max-length=950`, `x-overflow=drop-head`, `x-message-ttl=30000` sowie `prefetch=50`.
- **Warum an dieser Stelle:** Ohne instanzeigene Queue am Fanout-Exchange kommen Nachrichten gar nicht bei mehreren Instanzen an; die Grenzen schützen den Broker von Anfang an.
- **Auftrag an die KI:** «Erweitere `RabbitConfiguration` im `chat-service` um eine eindeutige, nicht dauerhafte `autoDelete`-Queue `chat.live.<kurz-uuid>` mit `x-max-length`, `x-overflow=drop-head` und `x-message-ttl`, binde sie an den Fanout-Exchange `chat.messages` und erstelle eine `liveListenerContainerFactory` mit 1 Consumer-Thread und konfigurierbarem Prefetch. Halte dich strikt an `CLAUDE.md` (keine Streams, Javadoc über jeder Klasse und Methode).»
- **Test:** Zwei Instanzen starten gegen echtes RabbitMQ und prüfen, dass zwei getrennte `chat.live.*`-Queues existieren und beim Beenden einer Instanz eine Queue verschwindet.
- **Geprüft und korrigiert:** `x-max-length` bewusst auf `950` und `prefetch` auf `50` gesetzt (statt 1000 + 250 Default), damit `messages_ready + messages_unacknowledged` in S6 garantiert nie über 1000 steigt.

## Schritt 2: Streng monotone Sendezeitstempel und Verlaufsabfrage (`MessageService`, `MessageRepository`)
- **Ziel:** `MessageService` vergibt streng steigende Mikrosekunden-Zeitstempel und publiziert ohne DB-Zugriff; `MessageRepository` bietet `findById` und `findAfter` für das Nachladen nach `Last-Event-ID`.
- **Warum an dieser Stelle:** Ein stabiles Nachladen ab `Last-Event-ID` braucht eindeutige, in PostgreSQL (`TIMESTAMPTZ`, Mikrosekunden) exakt reproduzierbare Zeitstempel.
- **Auftrag an die KI:** «Ergänze `MessageService` um einen synchronisierten, streng monoton steigenden Mikrosekunden-Zeitstempel (`nextMonotonicSentAt`) und `MessageRepository` um `findById(UUID)` sowie `findAfter(String roomId, Instant afterSentAt, UUID afterId)` mit Prepared Statements ohne Streams.»
- **Test:** Unit-Test in `MessageControllerTest` sowie Datenbankabfrage im Integrationstest.
- **Geprüft und korrigiert:** `room_id` als `VARCHAR(100)` statt strenger UUID-FK belassen, sodass sowohl UUID-Räume als auch freie Raumnamen wie `room-a` funktionieren.

## Schritt 3: SSE-Verwaltung, Ringpuffer und `Last-Event-ID`-Replay (`RecentMessageBuffer`, `ClientSubscription`, `StreamBroker`)
- **Ziel:** Clients pro Raum verwalten, beim Verbinden mit `Last-Event-ID` lückenlos aus PostgreSQL und Ringpuffer nachladen, parallel eintreffende Live-Events puffern und ohne Duplikate nahtlos in den Live-Betrieb wechseln.
- **Warum an dieser Stelle:** Die Race-Condition zwischen Nachladen und Live-Ereignissen ist der heikelste Punkt in S7 und gehört sauber gekapselt, bevor Listener und Controller angeschlossen werden.
- **Auftrag an die KI:** «Implementiere `RecentMessageBuffer`, `ClientSubscription` und `StreamBroker` im Paket `ch.benedict.m321.chat.stream`. Beim `subscribe` mit `Last-Event-ID` zuerst den Client im Replay-Modus registrieren, dann fehlende Nachrichten aus `MessageRepository` und `RecentMessageBuffer` zusammenführen, deduplizieren, chronologisch sortieren und danach gepufferte Live-Events flushen. Bei `@PreDestroy` alle offenen `SseEmitter` schliessen.»
- **Test:** Integrationstest `replaysMissingMessagesOnReconnectWithLastEventIdAndContinuesLive` (S7).
- **Geprüft und korrigiert:** `DataAccessException` beim Replay abgefangen, damit auch bei temporärem DB-Ausfall ein sauberer Fallback auf den Ringpuffer stattfindet; initialen `:connected`-Kommentar ergänzt, damit HTTP-Header sofort gesendet werden.

## Schritt 4: RabbitMQ-Listener und SSE-Controller (`LiveMessageListener`, `StreamController`)
- **Ziel:** `LiveMessageListener` liest rohe AMQP-Nachrichten aus `#{liveQueueName}` per `ObjectMapper`, speichert sie im `RecentMessageBuffer` und ruft `StreamBroker.publishToRoom(...)` auf; `StreamController` stellt `GET /stream?roomId=…` mit `Content-Type: text/event-stream` bereit.
- **Warum an dieser Stelle:** Verbindet alle fertigen Bausteine zum durchgängigen Anzeigeweg von RabbitMQ bis zum HTTP-Client.
- **Auftrag an die KI:** «Schreibe `LiveMessageListener` (liest rohe AMQP-`Message` mit `ObjectMapper`) und `StreamController` für `GET /stream?roomId=…` mit optionalem Header `Last-Event-ID` und `produces = MediaType.TEXT_EVENT_STREAM_VALUE`.»
- **Test:** `LiveDeliveryIntegrationTest` mit zwei realen Instanzen (S3) und Neuverbindung (S7).
- **Geprüft und korrigiert:** Sowohl `/stream` als auch `/api/stream` (und `/messages` sowie `/api/messages`) gemappt, damit alle Skript- und Plan-Pfade kompatibel sind.

## Schritt 5: Gesamtabnahme im Docker-Stack (S1–S8)
- **Ziel:** Alle acht Bewertung-2-Szenarien in Reihenfolge auf dem echten Docker-Compose-Stack nachweisen.
- **Warum zuletzt:** Skalierung (`--scale chat-service=2` / `1`), echtes `docker compose pause` mit 5000 Nachrichten (S6) und gestoppte Dienste (S5) lassen sich nur gegen echte Container zuverlässig verifizieren.
- **Auftrag an die KI:** «Führe `mvn clean test` (S1) sowie alle Docker-Szenarien S2 bis S8 für Bewertung 1 und Bewertung 2 nacheinander aus und behebe allfällige Probleme.»
- **Test:** Alle 8 Szenarien von Bewertung 1 und alle 8 Szenarien von Bewertung 2 bestehen vollständig.
- **Geprüft und korrigiert:** Nach dem vollständigen Durchlauf verifiziert und dokumentiert.
