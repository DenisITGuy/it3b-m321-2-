// Zeigt für jeden Raum einen Knopf. Der Raum, in dem man gerade ist, wird markiert.
// Die Komponente merkt sich selbst nichts: Welcher Raum aktiv ist, entscheidet App.
function RaumAuswahl({ raeume, aktuellerRaum, beiWahl }) {
  return (
    <nav className="raeume">
      {raeume.map((raumName) => (
        <button
          key={raumName}
          type="button"
          className={knopfKlasse(raumName, aktuellerRaum)}
          onClick={() => beiWahl(raumName)}
        >
          #{raumName}
        </button>
      ))}
    </nav>
  );
}

// Liefert die CSS-Klasse für einen Raum-Knopf: "aktiv" für den aktuellen Raum, sonst leer.
function knopfKlasse(raumName, aktuellerRaum) {
  if (raumName === aktuellerRaum) {
    return "aktiv";
  }
  return "";
}

export default RaumAuswahl;
