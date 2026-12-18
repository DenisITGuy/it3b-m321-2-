import { ladeVerlauf, streamAdresse } from "./chatApi.js";
import { letzteId } from "./nachrichten.js";

// Wie lange die App wartet, bevor sie nach einem endgültigen Abbruch selbst neu verbindet.
const NEUVERBINDEN_NACH_MS = 2000;

// Verbindet die Oberfläche live mit einem Raum: lädt zuerst den Verlauf, öffnet dann den
// SSE-Stream und verbindet nach einem Abbruch selbst neu. Gibt eine Funktion "stoppe" zurück,
// die alles wieder schliesst; App ruft sie beim Raumwechsel auf (S4).
// beiVerlauf bekommt die Liste des Verlaufs, beiNachricht jede neue Nachricht aus dem Stream.
export function starteLiveVerbindung(raum, beiVerlauf, beiNachricht) {
  // Diese Variablen gehören nur zu dieser einen Verbindung. Ein Raumwechsel ruft die Funktion
  // neu auf und bekommt eigene Variablen; die alte Verbindung kann die neue nicht stören.
  let gestoppt = false;
  let letzteBekannteId = null;
  let quelle = null;
  let wiederholTimer = null;

  // Öffnet den SSE-Stream. Mit letzteBekannteId holt der Server nach, was seither kam (S3, S5).
  function oeffneStream() {
    const adresse = streamAdresse(raum, letzteBekannteId);
    // EventSource ist im Browser eingebaut: Es hält eine HTTP-Verbindung offen und ruft
    // onmessage für jedes Ereignis auf, das der Server mit "data:" schickt.
    quelle = new EventSource(adresse);

    quelle.onmessage = function (ereignis) {
      const nachricht = JSON.parse(ereignis.data);
      // Merken, was wir zuletzt bekommen haben: Mit dieser id verbinden wir später neu.
      letzteBekannteId = nachricht.id;
      beiNachricht(nachricht);
    };

    quelle.onerror = function () {
      // onerror kommt in zwei Fällen:
      // 1. Die Verbindung ist abgerissen, der Browser versucht es selbst nochmal (readyState
      //    CONNECTING) und schickt dabei den Header Last-Event-ID. Dann tun wir nichts.
      // 2. Der Browser hat aufgegeben (readyState CLOSED), z. B. weil der Gateway mit 502
      //    antwortet, solange der chat-service neu startet. Dann müssen wir selbst neu verbinden.
      if (quelle.readyState !== EventSource.CLOSED) {
        return;
      }
      if (gestoppt) {
        return;
      }
      wiederholTimer = setTimeout(verbindeNeu, NEUVERBINDEN_NACH_MS);
    };
  }

  // Verbindet nach einem endgültigen Abbruch neu. Kennen wir eine letzte id, liefert der Server ab
  // dort nach. In einem leeren Raum gibt es keine id; dann laden wir den Verlauf nochmals, sonst
  // fehlten die Nachrichten, die während des Abbruchs geschrieben wurden.
  function verbindeNeu() {
    if (letzteBekannteId === null) {
      starte();
      return;
    }
    oeffneStream();
  }

  // Lädt den Verlauf und öffnet danach den Stream. Ohne Verlauf (z. B. Datenbank weg) wird trotzdem
  // live verbunden, nur ohne lastEventId; Live-Zustellung braucht die Datenbank nicht.
  async function starte() {
    let verlauf = [];
    try {
      verlauf = await ladeVerlauf(raum);
    } catch (fehler) {
      console.warn("Verlauf für #" + raum + " nicht geladen:", fehler.message);
    }
    // Während wir auf den Verlauf gewartet haben, kann der Raum schon gewechselt worden sein.
    // Dann gehört diese Antwort zu einem Raum, der nicht mehr angezeigt wird: nichts tun.
    if (gestoppt) {
      return;
    }
    beiVerlauf(verlauf);
    letzteBekannteId = letzteId(verlauf);
    oeffneStream();
  }

  // Beendet die Verbindung: Stream schliessen, geplantes Neuverbinden abbrechen.
  // Ohne close() bliebe die HTTP-Verbindung offen, und Nachrichten des alten Raums kämen weiter an.
  function stoppe() {
    gestoppt = true;
    if (quelle !== null) {
      quelle.close();
    }
    clearTimeout(wiederholTimer);
  }

  starte();
  return stoppe;
}
