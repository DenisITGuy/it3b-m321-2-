import { useEffect, useState } from "react";
import EingabeZeile from "./EingabeZeile.jsx";
import NachrichtenListe from "./NachrichtenListe.jsx";
import RaumAuswahl from "./RaumAuswahl.jsx";
import { starteLiveVerbindung } from "./liveVerbindung.js";
import { fuegeNachrichtHinzu } from "./nachrichten.js";

// Die festen Räume. Der chat-service hat keine Raumverwaltung; ein Raum ist einfach ein Name.
const RAEUME = ["allgemein", "m321", "pause"];

// Längster erlaubter Name. Der chat-service lehnt längere mit 400 ab, weil die Datenbank nur
// 100 Zeichen speichert. Das Eingabefeld lässt darum gar nicht erst mehr zu.
const MAX_NAME_LAENGE = 100;

// Oberste Komponente. Sie merkt sich Name, aktuellen Raum und die angezeigten Nachrichten
// und gibt sie an die Teile der Oberfläche weiter.
function App() {
  const [name, setzeName] = useState("");
  const [raum, setzeRaum] = useState("allgemein");
  const [nachrichten, setzeNachrichten] = useState([]);

  // Läuft beim Start und jedes Mal, wenn sich der Raum ändert ([raum] am Ende):
  // leert die Liste und verbindet live mit dem neuen Raum.
  useEffect(() => {
    // Der Verlauf ersetzt die ganze Liste.
    function beiVerlauf(verlauf) {
      setzeNachrichten(verlauf);
    }

    // Eine Live-Nachricht wird angehängt, aber nur, wenn ihre id noch fehlt (keine Doppelten, S5).
    // Wir übergeben setzeNachrichten eine Funktion statt einer Liste: So bekommen wir sicher die
    // aktuelle Liste, auch wenn mehrere Nachrichten kurz nacheinander eintreffen.
    function beiNachricht(neueNachricht) {
      setzeNachrichten((alteListe) => fuegeNachrichtHinzu(alteListe, neueNachricht));
    }

    setzeNachrichten([]);
    const stoppe = starteLiveVerbindung(raum, beiVerlauf, beiNachricht);
    // Die zurückgegebene Funktion ist die Aufräumfunktion. React ruft sie auf, bevor der Effekt
    // für den nächsten Raum läuft: Der alte Stream wird geschlossen, bevor der neue aufgeht (S4).
    return stoppe;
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
            maxLength={MAX_NAME_LAENGE}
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
