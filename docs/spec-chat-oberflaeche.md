# Spezifikation: Chat-Oberfläche mit Gateway (Bewertung 3)

> **Hinweis:** Diese Spezifikation wurde **ohne** den offiziellen Auftrag zu Bewertung 3 geschrieben.
> Grundlage sind `PLANUNG.md`, der bestehende `chat-service` und die Prüfpunkte, die der grill-Skill
> für Abgabe 3 nennt. Sobald der Auftrag vorliegt, wird diese Datei mit ihm abgeglichen.

## 1. Worum es geht

Bisher kann man den Chat nur mit `curl` oder Swagger bedienen. Abgabe 3 baut die erste echte
Oberfläche: eine **React-App im Browser**, mit der man einen Raum wählt, den Verlauf sieht,
Nachrichten schickt und die Nachrichten anderer **live** bekommt. Davor steht ein **Gateway (nginx)**
als einziger Eingang in den Stack.

**Erfolg heisst:** Zwei Browserfenster im selben Raum schreiben sich gegenseitig, die Nachricht
erscheint im anderen Fenster ohne Neuladen. Das bleibt so, auch wenn man den Raum wechselt oder den
`chat-service` neu startet. Und jede Zeile kann im Code-Review erklärt werden.

### Ziele
- Oberfläche in `web-ui/` (React), ausgeliefert vom `gateway` auf `http://localhost:8080`.
- Senden, Verlauf, Live-Empfang, Raumwechsel, Neuverbindung, sichere Anzeige, Fehler beim Senden.
- `gateway/` mit nginx: liefert die App aus und leitet `/api/…` an den `chat-service` weiter.

### Nicht-Ziele (bewusst weggelassen)
- **Kein Login mit Keycloak.** Der Name wird oben in ein Feld eingetippt.
- **Keine Raumverwaltung.** Die Räume sind eine feste Liste in der App, weil der `chat-service`
  keine Raum-API hat.
- **Kein JavaFX-Client**, kein Styling-Framework, kein TypeScript.

### Anti-Ziele (wäre ein Fehlschlag, auch wenn es läuft)
- Code, den die lernende Person nicht Zeile für Zeile erklären kann (eigene Hooks, Context,
  Zustandsbibliotheken, `dangerouslySetInnerHTML`).
- CORS-Freigaben im `chat-service`, um ein Problem zu verdecken, das der Gateway lösen soll.
- Doppelt angezeigte Nachrichten nach einer Neuverbindung.

---

## 2. Ansätze und Entscheidung

| Ansatz | Vorteil | Nachteil |
|---|---|---|
| **A) HTML + JavaScript ohne Framework** | Kein Build, sehr wenig Stoff | Widerspricht `PLANUNG.md` (React) |
| **B) React mit Vite** ✅ | Entspricht `PLANUNG.md`, Oberfläche in Komponenten | JSX, `useState`, `useEffect` und npm-Build müssen erklärt werden |

**Gewählt: B**, entschieden von der lernenden Person. Damit B erklärbar bleibt, gelten diese
Grenzen: nur `useState` und `useEffect`, keine eigenen Hooks, kein Router, keine weiteren
Bibliotheken ausser React und Vite (und Vitest für Tests).

---

## 3. Aufbau

```text
Browser ──► localhost:8080 ──► gateway (nginx)
                                  ├─ /          → statische React-App (web-ui, gebaut mit Vite)
                                  ├─ /api/stream → chat-service:8080  (SSE, ohne Puffer)
                                  └─ /api/…      → chat-service:8080
```

- Der `gateway` ist der **einzige** Dienst mit veröffentlichtem Port (`8080:8080`).
- App und API kommen vom selben Ursprung (`localhost:8080`). Darum braucht es **kein CORS**.
- Das Gateway-Image wird in zwei Stufen gebaut: Stufe 1 (`node`) baut `web-ui/` mit Vite,
  Stufe 2 (`nginx`) bekommt nur das fertige `dist/` und die `nginx.conf`.

### Dateien

| Datei | Aufgabe |
|---|---|
| `web-ui/src/main.jsx` | Startet React und hängt `App` in die Seite |
| `web-ui/src/App.jsx` | Hält Name, Raum, Nachrichten; öffnet und schliesst den Stream |
| `web-ui/src/RaumAuswahl.jsx` | Knöpfe für die festen Räume |
| `web-ui/src/NachrichtenListe.jsx` | Zeigt die Nachrichten als Text an |
| `web-ui/src/EingabeZeile.jsx` | Textfeld und Senden-Knopf, Fehlermeldung |
| `web-ui/src/chatApi.js` | `fetch` für Verlauf und Senden, Adresse für den Stream |
| `web-ui/src/nachrichten.js` | Reine Hilfsfunktionen: Verlauf umdrehen, Doppelte erkennen |
| `web-ui/src/nachrichten.test.js` | Vitest-Tests für `nachrichten.js` |
| `gateway/nginx.conf` | Auslieferung und Weiterleitung |
| `gateway/Dockerfile` | Zweistufiger Build |
| `chat-service/…/StreamController.java` | Nimmt zusätzlich `?lastEventId=` an |

---

## 4. Vertrag zum `chat-service`

Die App benutzt nur Endpunkte, die es schon gibt, plus eine Ergänzung:

| Zweck | Aufruf | Bemerkung |
|---|---|---|
| Verlauf | `GET /api/messages?roomId=<raum>&limit=50` | Liefert **neueste zuerst**; die App dreht die Liste um |
| Senden | `POST /api/messages` mit `{"roomId","sender","text"}` | Antwort `202` mit der Nachricht inkl. `id` |
| Live | `GET /api/stream?roomId=<raum>` | SSE, jedes Ereignis mit `id:` und `data:` |
| Live nach Abbruch | `GET /api/stream?roomId=<raum>&lastEventId=<uuid>` | **Neu.** Gleiche Wirkung wie der Header `Last-Event-ID` |

**Warum der neue Parameter:** Ein `EventSource` im Browser kann keine eigenen Header setzen.
Den Header `Last-Event-ID` schickt der Browser nur bei seiner **eigenen** automatischen
Neuverbindung. Antwortet der Gateway aber mit `502` (weil der `chat-service` gerade neu startet),
gibt `EventSource` endgültig auf. Dann muss die App selbst ein neues `EventSource` öffnen, und die
letzte ID geht nur noch über die Adresse. Ist beides gesetzt, gilt der Header.

---

## 5. Verhalten in den Szenarien (S1–S8)

- **S1 – Ein Eingang, kein CORS:** Der Browser kennt nur `localhost:8080`. Alle Aufrufe der App
  sind relative Pfade (`/api/…`). nginx leitet sie im Docker-Netz an `chat-service:8080` weiter.
  `chat-service`, `rabbitmq` und `postgres` haben weiterhin keinen Host-Port.
- **S2 – Senden und Live-Empfang:** Schickt jemand eine Nachricht, sehen die anderen im selben Raum sie spätestens nach 2 Sekunden, ganz ohne Neuladen. Die Liste springt dabei automatisch zur neuesten Nachricht. Der Sender fügt seine eigene Nachricht nicht selbst hinzu, sondern bekommt sie wie alle anderen über den Stream zurück – so steht sie bei ihm genau einmal.
- **S3 – Verlauf beim Betreten:** Beim Öffnen eines Raums lädt die App die letzten 50 Nachrichten,
  älteste oben. Danach öffnet sie den Stream mit der ID der neuesten Verlaufsnachricht als
  `lastEventId`. So holt der Server nach, was zwischen Verlauf und Stream gesendet wurde.
- **S4 – Raumwechsel:** Beim Wechsel wird der Stream des alten Raums geschlossen (`close()` in der
  Aufräumfunktion von `useEffect`), bevor der neue geöffnet wird. Pro Fenster ist immer genau ein
  Stream offen. Nachrichten des alten Raums erscheinen nicht mehr.
- **S5 – Neuverbindung ohne Doppelte:** Die App merkt sich immer die ID der letzten Nachricht, die sie angezeigt hat. Reisst die Verbindung ab und der Browser gibt auf, macht sie nach 2 Sekunden selbst einen neuen Stream auf und schickt diese ID als lastEventId mit. Alles, was in der Zwischenzeit gesendet wurde, kommt dann nach. Bevor eine Nachricht eingefügt wird, prüft die App, ob ihre id schon in der Liste steht – so landet nichts doppelt. Gab es noch gar keine Nachricht im Raum, existiert auch keine ID; in dem Fall holt die App einfach den Verlauf nochmal.
- **S6 – Fremder Text als Text:** Nachrichten werden mit `{nachricht.text}` in JSX angezeigt. React
  setzt das als Text ein, nicht als HTML. Ein Text wie `<img src=x onerror=alert(1)>` erscheint
  wörtlich und führt nichts aus. `dangerouslySetInnerHTML` kommt nirgends vor.
- **S7 – Senden schlägt fehl:** Klappt das Senden nicht, weil der Server nicht erreichbar ist oder etwas anderes als 202 antwortet, bleibt der Text im Feld und darunter wird eine Fehlermeldung angezeigt. Geleert wird das Feld erst, wenn der Server die Nachricht bestätigt hat. Wechselt man den Raum, verschwindet die alte Meldung, der getippte Text bleibt aber erhalten. Da die Verbindung nach 3 Sekunden aufgegeben wird, weiss man schnell Bescheid, wenn der chat-service oder RabbitMQ nicht läuft, statt erst nach einer Minute. Leere Texte oder ein fehlender Name werden gar nicht erst losgeschickt.
- **S8 – Code-Qualität:** `CLAUDE.md` gilt auch für JavaScript: eine Anweisung pro Zeile, `for`
  statt `map`/`filter`-Ketten ausserhalb von JSX, sprechende deutsche Namen, über jeder Funktion
  ein Kommentar, Netzwerk- und Stream-Stellen kommentiert. In JSX ist `.map()` zum Anzeigen einer
  Liste erlaubt, weil React es so vorsieht.

### Proxy-Regeln für den Stream (`gateway/nginx.conf`)
| Regel | Warum |
|---|---|
| `proxy_buffering off` | Sonst sammelt nginx Ereignisse und schickt sie verspätet oder gar nicht |
| `proxy_read_timeout 1h` | Der Stream sendet keinen Herzschlag; nginx würde ihn sonst nach 60 s trennen |
| `proxy_http_version 1.1` und `Connection ""` | Die Verbindung zum `chat-service` bleibt offen |
| `resolver 127.0.0.11` und `proxy_pass` über eine Variable | nginx sucht `chat-service` bei jeder Anfrage neu im Docker-DNS. So startet nginx auch, wenn der `chat-service` noch nicht läuft, und findet ihn nach einem Neustart wieder |

---

## 6. Messbare Abnahmekriterien

- **S1:** `docker compose up -d --build` → `docker compose ps` zeigt nur beim `gateway` einen
  Host-Port. Im Browser-Netzwerk-Tab gehen alle Aufrufe an `localhost:8080`, keiner hat einen
  CORS-Fehler. `chat-service` enthält keine CORS-Konfiguration.
- **S2:** Zwei Fenster, beide in `allgemein`, verschiedene Namen. Fenster 1 sendet 5 Nachrichten
  → Fenster 2 zeigt alle 5 innert 2 s, Fenster 1 zeigt jede genau einmal.
- **S3:** Fenster neu laden → die letzten Nachrichten des Raums stehen da, älteste oben.
- **S4:** Fenster 2 wechselt zu `m321`, Fenster 1 sendet in `allgemein` → Fenster 2 zeigt nichts
  davon. Im Netzwerk-Tab von Fenster 2 ist nur noch ein Stream offen (der alte ist beendet).
- **S5:** Beide Fenster in `allgemein`, je ein paar Nachrichten sichtbar. `docker compose stop
  chat-service`, 10 s warten, `docker compose start chat-service`. Ohne Neuladen öffnet Fenster 2
  von selbst einen neuen Stream; im Netzwerk-Tab steht in dessen Adresse `lastEventId=<id der
  letzten Nachricht>`. Danach sendet Fenster 1 → Fenster 2 zeigt die neue Nachricht genau einmal,
  keine der alten erscheint ein zweites Mal. (Dass der Server mit `lastEventId` genau die
  fehlenden Nachrichten nachliefert, ist seit Bewertung 2, S7, getestet; hier kommt ein JUnit-Test
  für den neuen Parameter dazu.)
- **S6:** Senden von `<b>fett</b>` und `<img src=x onerror=alert(1)>` → beide erscheinen wörtlich,
  kein Fettdruck, kein Alert.
- **S7:** `docker compose stop chat-service`, Text eingeben, senden → Fehlermeldung, Text bleibt im
  Feld. `docker compose start chat-service`, nochmals senden → Feld leert sich, Nachricht erscheint.
- **S8:** `npm test` in `web-ui/` und `mvn clean test` im Wurzelverzeichnis grün. Durchsicht von
  `web-ui/src/` und `gateway/` gegen `CLAUDE.md`.

---

## 7. Dem Umsetzer überlassen
- Aussehen (Farben, Abstände) in einer einzigen `style.css`, schlicht.
- Namen der festen Räume (Vorschlag: `allgemein`, `m321`, `pause`).
- Vite- und React-Version (aktuelle stabile).
- **Entscheid des Umsetzers:** `main.jsx` verzichtet auf `<StrictMode>`. StrictMode lässt jeden
  `useEffect` im Entwicklungsmodus doppelt laufen; im Netzwerk-Tab sähe man dann zwei Streams pro
  Raum, was beim Erklären von S4 nur verwirrt.
- Ob der Vite-Entwicklungsserver `/api` an `localhost:8080` weiterleitet, damit man ohne Docker-Build
  an der Oberfläche arbeiten kann.
