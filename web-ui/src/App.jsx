import { useEffect, useState } from "react";
import EingabeZeile from "./EingabeZeile.jsx";
import NachrichtenListe from "./NachrichtenListe.jsx";
import RaumAuswahl from "./RaumAuswahl.jsx";
import { ladeVerlauf } from "./chatApi.js";

// Die festen Räume. Der chat-service hat keine Raumverwaltung; ein Raum ist einfach ein Name.
const RAEUME = ["allgemein", "m321", "pause"];

// Oberste Komponente. Sie merkt sich Name, aktuellen Raum und die angezeigten Nachrichten
// und gibt sie an die Teile der Oberfläche weiter.
function App() {
  const [name, setzeName] = useState("");
  const [raum, setzeRaum] = useState("allgemein");
  const [nachrichten, setzeNachrichten] = useState([]);

  // Läuft beim Start und jedes Mal, wenn sich der Raum ändert: lädt den Verlauf des Raums.
  // Vorläufig; im nächsten Schritt übernimmt das die Live-Verbindung.
  useEffect(() => {
    let abgebrochen = false;
    setzeNachrichten([]);
    ladeVerlauf(raum)
      .then((verlauf) => {
        // Wurde inzwischen der Raum gewechselt, gehört diese Antwort zum alten Raum.
        if (!abgebrochen) {
          setzeNachrichten(verlauf);
        }
      })
      .catch(() => {
        // Ohne Verlauf bleibt die Liste leer; Senden funktioniert trotzdem.
      });
    // Aufräumfunktion: React ruft sie auf, bevor der Effekt für den neuen Raum läuft.
    return () => {
      abgebrochen = true;
    };
  }, [raum]);

  return (
    <main className="chat">
      <header>
        <h1>M321 Chat</h1>
        <label>
          Dein Name{" "}
          <input
            type="text"
            value={name}
            onChange={(ereignis) => setzeName(ereignis.target.value)}
            placeholder="z. B. denis"
          />
        </label>
      </header>
      <RaumAuswahl raeume={RAEUME} aktuellerRaum={raum} beiWahl={setzeRaum} />
      <NachrichtenListe nachrichten={nachrichten} />
      <EingabeZeile name={name} raum={raum} />
    </main>
  );
}

export default App;
