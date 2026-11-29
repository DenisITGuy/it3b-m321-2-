-- Datenbankschema der Chat-App (Modul M321).
-- Wird vom PostgreSQL-Container beim allerersten Start automatisch ausgefuehrt.

CREATE TABLE IF NOT EXISTS message (
    -- Die ID wird vom chat-service vergeben, nicht von der Datenbank.
    -- Nur so kann der batch-writer Pakete mit ON CONFLICT (id) DO NOTHING wiederholen.
    id       UUID         PRIMARY KEY,
    -- Raum-Kennung (UUID oder Raumname); ohne Fremdschluessel auf room,
    -- da die Raumverwaltung nicht Teil von Bewertung 1 und 2 ist.
    room_id  VARCHAR(100) NOT NULL,
    sender   VARCHAR(100) NOT NULL,
    text     TEXT         NOT NULL,
    -- Sendezeitpunkt vom chat-service (kein DEFAULT now(), sonst haette ein ganzes Paket dieselbe Zeit).
    sent_at  TIMESTAMPTZ  NOT NULL
);

-- Index fuer schnelles Lesen des Raumverlaufs und fuer das Nachladen ab Last-Event-ID.
CREATE INDEX IF NOT EXISTS idx_message_room_time ON message (room_id, sent_at ASC, id ASC);
