import { verlaufInZeitfolge } from "./nachrichten.js";

// Alle Netzwerkaufrufe der App an den chat-service.
// Die Pfade sind relativ ("/api/..."): Der Browser schickt sie an dieselbe Adresse, von der die
// Seite kam, also an den Gateway auf localhost:8080. Der leitet sie im Docker-Netz an den
// chat-service weiter. Weil alles vom selben Ursprung kommt, braucht es kein CORS.

// Wie viele Nachrichten beim Betreten eines Raums geladen werden.
const VERLAUF_LIMIT = 50;

// Lädt die letzten Nachrichten eines Raums und liefert sie älteste zuerst.
// Es gibt sie, damit man beim Betreten eines Raums sieht, was vorher geschrieben wurde (S3).
export async function ladeVerlauf(raum) {
  const raumKodiert = encodeURIComponent(raum);
  const adresse = "/api/messages?roomId=" + raumKodiert + "&limit=" + VERLAUF_LIMIT;
  // fetch schickt die Anfrage übers Netz und wartet (await), bis die Antwort da ist.
  const antwort = await fetch(adresse);
  // fetch wirft bei 404 oder 500 keinen Fehler, es meldet nur antwort.ok = false.
  // Deshalb prüfen wir selbst und werfen, damit der Aufrufer den Fehler bemerkt.
  if (!antwort.ok) {
    throw new Error("Verlauf konnte nicht geladen werden (Status " + antwort.status + ")");
  }
  const verlaufNeuesteZuerst = await antwort.json();
  return verlaufInZeitfolge(verlaufNeuesteZuerst);
}

// Schickt eine neue Nachricht an den chat-service und liefert die angenommene Nachricht mit id.
// Wirft bei jeder Antwort ausser 202 und wenn der Server nicht erreichbar ist; dann bleibt der
// Text in der Oberfläche stehen (S7).
export async function sendeNachricht(raum, name, text) {
  const nachricht = {
    roomId: raum,
    sender: name,
    text: text,
  };
  const optionen = {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(nachricht),
  };
  // Ist der Server gar nicht erreichbar, wirft fetch hier selbst einen Fehler.
  // Wir fangen ihn absichtlich nicht ab: Er soll bis zur Oberfläche durchgehen.
  const antwort = await fetch("/api/messages", optionen);
  // Der chat-service antwortet mit 202 Accepted: angenommen, gespeichert wird später im batch-writer.
  if (antwort.status !== 202) {
    throw new Error("Senden fehlgeschlagen (Status " + antwort.status + ")");
  }
  const angenommeneNachricht = await antwort.json();
  return angenommeneNachricht;
}

// Baut die Adresse für den Live-Stream eines Raums.
// Mit letzterId holt der Server beim Verbinden die Nachrichten nach, die danach kamen.
// Die id muss in die Adresse, weil ein neues EventSource keinen Header setzen kann.
export function streamAdresse(raum, letzteId) {
  const raumKodiert = encodeURIComponent(raum);
  let adresse = "/api/stream?roomId=" + raumKodiert;
  if (letzteId !== null) {
    const idKodiert = encodeURIComponent(letzteId);
    adresse = adresse + "&lastEventId=" + idKodiert;
  }
  return adresse;
}
