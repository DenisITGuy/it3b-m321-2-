import { useEffect } from "react";

// Unter dieser id findet scrolleAnsEnde die Liste in der Seite wieder.
const LISTEN_ID = "nachrichten-liste";

// Zeigt die Nachrichten eines Raums untereinander an, älteste oben.
// Der Text steht als {nachricht.text} im JSX. React setzt ihn dadurch als reinen Text in die
// Seite, nicht als HTML: Schreibt jemand "<img src=x onerror=alert(1)>", erscheint genau dieser
// Text, und es wird nichts ausgeführt (S6).
function NachrichtenListe({ nachrichten }) {
  // Läuft jedes Mal, wenn sich die Liste geändert hat ([nachrichten] am Ende), und zwar erst,
  // nachdem React die neue Nachricht in die Seite gesetzt hat. Vorher wäre die Liste noch zu kurz.
  useEffect(() => {
    scrolleAnsEnde();
  }, [nachrichten]);

  if (nachrichten.length === 0) {
    return <p className="leer">Noch keine Nachrichten in diesem Raum.</p>;
  }
  return (
    <ul className="nachrichten" id={LISTEN_ID}>
      {nachrichten.map((nachricht) => (
        // key hilft React, jede Zeile wiederzuerkennen; die id ist pro Nachricht eindeutig.
        <li key={nachricht.id}>
          <span className="absender">{nachricht.sender}</span>
          <span className="zeit">{uhrzeit(nachricht.sentAt)}</span>
          <p className="text">{nachricht.text}</p>
        </li>
      ))}
    </ul>
  );
}

// Scrollt die Liste ganz nach unten, damit man die neueste Nachricht sieht, ohne selbst zu scrollen.
function scrolleAnsEnde() {
  const liste = document.getElementById(LISTEN_ID);
  // In einem leeren Raum steht statt der Liste nur ein Hinweis da, dann gibt es nichts zu scrollen.
  if (liste === null) {
    return;
  }
  // scrollHeight ist die Höhe des ganzen Inhalts, scrollTop die Stelle, ab der man ihn sieht.
  liste.scrollTop = liste.scrollHeight;
}

// Macht aus dem Zeitstempel des Servers (z. B. "2026-12-14T10:00:00Z") eine Uhrzeit wie "11:00".
function uhrzeit(sentAt) {
  const zeitpunkt = new Date(sentAt);
  return zeitpunkt.toLocaleTimeString("de-CH", { hour: "2-digit", minute: "2-digit" });
}

export default NachrichtenListe;
