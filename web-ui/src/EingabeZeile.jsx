import { useEffect, useState } from "react";
import { sendeNachricht } from "./chatApi.js";
import { darfSenden } from "./nachrichten.js";

// Textfeld und Senden-Knopf. Schickt die Nachricht an den chat-service und zeigt einen Fehler an,
// wenn das nicht klappt. Die gesendete Nachricht fügt sie NICHT selbst in die Liste ein: Sie kommt
// wie jede andere über den Live-Stream zurück, so erscheint sie überall genau einmal.
function EingabeZeile({ name, raum }) {
  const [text, setzeText] = useState("");
  const [fehlermeldung, setzeFehlermeldung] = useState("");
  const [sendetGerade, setzeSendetGerade] = useState(false);

  // Läuft bei jedem Raumwechsel ([raum] am Ende): Eine Fehlermeldung gehört zum alten Raum und
  // verschwindet. Der Text bleibt stehen, damit nichts Getipptes verloren geht.
  useEffect(() => {
    setzeFehlermeldung("");
  }, [raum]);

  // Läuft beim Klick auf "Senden" und bei Enter im Textfeld (beides löst das Formular aus).
  async function beimSenden(ereignis) {
    // Ohne preventDefault würde der Browser das Formular klassisch abschicken und die Seite neu laden.
    ereignis.preventDefault();
    if (!darfSenden(name, text)) {
      return;
    }
    // Knopf sperren, solange die Anfrage unterwegs ist. Sonst schickt ein Doppelklick die
    // Nachricht zweimal, und der Server vergibt zwei verschiedene ids.
    setzeSendetGerade(true);
    setzeFehlermeldung("");
    try {
      await sendeNachricht(raum, name.trim(), text);
      // Erst nach einer erfolgreichen Antwort leeren. Bei einem Fehler springen wir direkt in
      // catch, diese Zeile läuft nicht, und der Text bleibt stehen (S7).
      setzeText("");
    } catch (fehler) {
      setzeFehlermeldung("Senden fehlgeschlagen: " + fehler.message + ". Dein Text ist noch da.");
    }
    setzeSendetGerade(false);
  }

  const knopfGesperrt = sendetGerade || !darfSenden(name, text);

  return (
    <form className="eingabe" onSubmit={beimSenden}>
      <input
        type="text"
        value={text}
        onChange={(ereignis) => setzeText(ereignis.target.value)}
        placeholder={"Nachricht an #" + raum}
      />
      <button type="submit" disabled={knopfGesperrt}>
        Senden
      </button>
      {fehlermeldung !== "" && <p className="fehler">{fehlermeldung}</p>}
    </form>
  );
}

export default EingabeZeile;
