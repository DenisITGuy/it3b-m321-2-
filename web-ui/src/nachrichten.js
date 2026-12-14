// Kleine Hilfsfunktionen rund um die Nachrichtenliste.
// Sie greifen weder aufs Netz noch auf React zu und lassen sich deshalb ohne Browser testen.
// Eine Nachricht sieht so aus, wie der chat-service sie liefert: { id, roomId, sender, text, sentAt }.

// Dreht den Verlauf vom Server in die Anzeigereihenfolge (älteste oben).
// Es braucht sie, weil GET /api/messages die neueste Nachricht zuerst liefert.
export function verlaufInZeitfolge(verlaufNeuesteZuerst) {
  const inZeitfolge = [];
  // Von hinten nach vorne durchlaufen: Das letzte Element vom Server ist die älteste Nachricht.
  // So entsteht eine neue Liste, und die Liste vom Server bleibt, wie sie war.
  for (let position = verlaufNeuesteZuerst.length - 1; position >= 0; position--) {
    inZeitfolge.push(verlaufNeuesteZuerst[position]);
  }
  return inZeitfolge;
}

// Sagt, ob eine Nachricht mit dieser id schon in der Liste steht.
// Das ist die Grundlage dafür, dass nach einer Neuverbindung nichts doppelt erscheint.
export function enthaeltNachricht(liste, id) {
  for (const nachricht of liste) {
    if (nachricht.id === id) {
      return true;
    }
  }
  return false;
}

// Fügt eine Nachricht hinten an, aber nur, wenn ihre id noch nicht vorkommt.
// Wichtig für React: Bei einer Änderung entsteht eine NEUE Liste. React vergleicht nur, ob es
// noch dieselbe Liste ist, und zeichnet die Seite sonst nicht neu. Ist die Nachricht schon da,
// geben wir absichtlich dieselbe Liste zurück, dann muss React auch nichts neu zeichnen.
export function fuegeNachrichtHinzu(liste, neueNachricht) {
  const schonDa = enthaeltNachricht(liste, neueNachricht.id);
  if (schonDa) {
    return liste;
  }
  const neueListe = [...liste];
  neueListe.push(neueNachricht);
  return neueListe;
}

// Liefert die id der neuesten Nachricht in der Liste, oder null, wenn die Liste leer ist.
// Diese id schickt die App beim Öffnen des Streams als lastEventId mit.
export function letzteId(liste) {
  if (liste.length === 0) {
    return null;
  }
  const letzteNachricht = liste[liste.length - 1];
  return letzteNachricht.id;
}

// Sagt, ob mit diesem Namen und diesem Text gesendet werden darf.
// Der chat-service lehnt leere Felder sowieso mit 400 ab; wir prüfen vorher, damit der
// Senden-Knopf gar nicht erst klickbar ist und keine unnötige Anfrage übers Netz geht.
export function darfSenden(name, text) {
  // trim() entfernt Leerzeichen am Anfang und am Ende. "   " wird so zu "" (leer).
  const nameOhneRand = name.trim();
  const textOhneRand = text.trim();
  if (nameOhneRand === "" || textOhneRand === "") {
    return false;
  }
  return true;
}
