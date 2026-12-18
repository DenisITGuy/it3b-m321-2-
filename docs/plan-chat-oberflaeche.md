# Umsetzungsplan: Chat-Oberfläche mit Gateway (Bewertung 3)

> **Für die Umsetzung:** Schritt für Schritt abarbeiten (Kästchen `- [ ]`). Nach jedem Task stellt
> Claude der lernenden Person 2–3 Fragen zum neuen Code und committet erst nach der Antwort
> (`.claude/rules/grill-regeln.md`). Die Antworten kommen als Stichwort in «Geprüft und korrigiert».

**Ziel:** Eine React-Oberfläche, mit der man über den nginx-Gateway Nachrichten in Räumen sendet und
live empfängt.

**Aufbau:** `web-ui/` ist eine Vite-React-App ohne Router und ohne Zusatzbibliotheken. Die ganze
Netzwerk- und Stream-Logik liegt in normalen JavaScript-Dateien (`chatApi.js`,
`liveVerbindung.js`, `nachrichten.js`), die mit Vitest getestet werden; die Komponenten zeigen nur
an. `gateway/` baut die App und liefert sie mit nginx aus, zusammen mit den Weiterleitungen an den
`chat-service`.

**Technik:** React (aktuelle stabile Version), Vite, Vitest, nginx (alpine), Spring Boot (bestehend).

**Spezifikation:** `docs/spec-chat-oberflaeche.md`

## Globale Vorgaben (gelten für jeden Task)

- JavaScript, **kein TypeScript**. In React nur `useState` und `useEffect`, keine eigenen Hooks,
  kein Context, **kein `<StrictMode>`**, **kein `dangerouslySetInnerHTML`**.
- Abhängigkeiten nur: `react`, `react-dom`, `vite`, `@vitejs/plugin-react`, `vitest`.
- Alle Aufrufe aus dem Browser sind **relative Pfade** `/api/…`. Keine CORS-Konfiguration im
  `chat-service`.
- Der `gateway` ist der **einzige** Dienst mit Host-Port: `8080:8080`.
- Feste Räume: `allgemein`, `m321`, `pause`. Verlauf: `limit=50`. Neuverbindung nach **2000 ms**.
- `CLAUDE.md` gilt auch für JavaScript: eine Anweisung pro Zeile, `for` statt `map`/`filter`
  ausserhalb von JSX (in JSX ist `.map()` zum Anzeigen erlaubt), deutsche sprechende Namen, über
  jeder Funktion 1–2 Sätze Kommentar, Netzwerk- und Stream-Stellen kommentiert. Bestehender
  Java-Code bleibt bei seinen englischen Namen.

## Review-Fokus (Fälle, die leicht übersehen werden)

1. **Raumwechsel, während der Verlauf noch lädt:** Der Stream des alten Raums darf danach nicht
   mehr geöffnet werden. → Test in Task 4.
2. **Verlauf schlägt fehl (DB weg):** Live muss trotzdem laufen; die App öffnet den Stream ohne
   `lastEventId`. → Test in Task 4.
3. **Name oder Text nur aus Leerzeichen:** wird nicht gesendet. → Test in Task 2 (`darfSenden`).
4. **Doppelklick auf «Senden»:** Während eine Anfrage läuft, ist der Knopf gesperrt, sonst kommt die
   Nachricht zweimal. → Abnahme in Task 6 (S7).
5. **Server antwortet mit 400 oder 500:** gleiche Behandlung wie «nicht erreichbar» (Text bleibt,
   Meldung erscheint). → Test in Task 3.

---

### Task 1: `chat-service` nimmt `lastEventId` auch als Parameter an

- **Ziel:** `GET /api/stream?roomId=…&lastEventId=<uuid>` wirkt wie der Header `Last-Event-ID`.
- **Warum an dieser Stelle:** Die App kann ohne diese Änderung nach einem Neustart nicht lückenlos
  neu verbinden (Spezifikation, Abschnitt 4). Sie ist klein und unabhängig, also zuerst.
- **Auftrag an die KI:** «Ergänze `StreamController.stream` um den optionalen Parameter
  `lastEventId`. Ist der Header `Last-Event-ID` gesetzt, gilt der Header, sonst der Parameter.
  Ungültige Werte geben weiterhin 400. Halte dich an `CLAUDE.md`.»

**Dateien:**
- Ändern: `chat-service/src/main/java/ch/benedict/m321/chat/stream/StreamController.java`
- Neu: `chat-service/src/test/java/ch/benedict/m321/chat/stream/StreamControllerTest.java`

**Schnittstellen:**
- Nutzt: `StreamBroker.subscribe(String roomId, UUID lastEventId)` (bestehend)
- Liefert: Query-Parameter `lastEventId` an `/stream` und `/api/stream`

- [x] **Schritt 1: Test schreiben** — `@WebMvcTest(StreamController.class)`, `@MockitoBean
  StreamBroker`, `subscribe(...)` gibt `new SseEmitter()` zurück. Drei Tests:
  - `lastEventIdAsQueryParameterIsPassedToBroker`: `GET /api/stream?roomId=allgemein&lastEventId=aaaaaaaa-0000-0000-0000-000000000001`
    → `verify(streamBroker).subscribe("allgemein", UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001"))`
  - `headerWinsOverQueryParameter`: Header `Last-Event-ID: aaaaaaaa-0000-0000-0000-000000000001`,
    Parameter `bbbbbbbb-0000-0000-0000-000000000002` → `subscribe` mit der `aaaaaaaa…`-UUID
  - `invalidQueryParameterIsRejected`: `lastEventId=kaputt` → Status 400, `subscribe` nie aufgerufen
- [x] **Schritt 2: Test laufen lassen, er muss fehlschlagen**
  `mvn -pl chat-service test -Dtest=StreamControllerTest` → die ersten beiden FAIL (`subscribe` mit `null`)
- [x] **Schritt 3: Umsetzen** — Parameter `@RequestParam(value = "lastEventId", required = false)
  String lastEventIdParameter`; neue Methode `private String chooseLastEventId(String header,
  String parameter)` gibt den Header zurück, wenn er nicht leer ist, sonst den Parameter. Danach wie
  bisher `parseLastEventId(...)`. Swagger-`@Parameter`-Beschreibung ergänzen.
- [x] **Schritt 4: Tests grün** — `mvn -pl chat-service test` → alle PASS (auch die bestehenden)
- [x] **Schritt 5: Fragen an die lernende Person, dann Commit**
  `git commit -m "feat(chat-service): lastEventId auch als Query-Parameter"`

**Geprüft und korrigiert:** Test `headerWinsOverQueryParameter` war schon vor der Änderung grün
(der Header war bisher der einzige Weg); rot waren die beiden anderen. Nachfragen: Vorrang des
Headers richtig begründet (Browser setzt ihn bei eigener Neuverbindung, aktueller); `never()` statt
nur 400 richtig erklärt (keine Nebenwirkung). Korrigiert: Unbekannte `lastEventId` liefert **nichts**
nach (nicht den ganzen Ringpuffer), weil `findAfterId` bei unbekannter ID `null` gibt und der
Zeit-Rückweg nur mit `anchor` läuft; der Client bekommt danach nur neue Nachrichten.

---

### Task 2: Grundgerüst `web-ui` und Hilfsfunktionen für Nachrichten

- **Ziel:** Eine startbare Vite-React-App und getestete Hilfsfunktionen, auf denen alles Weitere
  aufbaut.
- **Warum an dieser Stelle:** Die Funktionen gegen Doppelte und für die Reihenfolge sind der Kern
  von S3 und S5; als reine Funktionen lassen sie sich ohne Browser testen.
- **Auftrag an die KI:** «Lege `web-ui/` als Vite-React-App in JavaScript an (ohne Vorlage-Beispiele
  und ohne StrictMode) und schreibe `nachrichten.js` mit Vitest-Tests.»

**Dateien:**
- Neu: `web-ui/package.json` (Skripte `dev`, `build`, `test` = `vitest run`), `web-ui/vite.config.js`
  (Plugin React; Entwicklungsserver leitet `/api` an `http://localhost:8080` weiter),
  `web-ui/index.html`, `web-ui/src/main.jsx`, `web-ui/src/App.jsx` (vorerst nur Überschrift
  «M321 Chat»), `web-ui/src/style.css`, `web-ui/src/nachrichten.js`,
  `web-ui/src/nachrichten.test.js`
- Ändern: `.gitignore` → `node_modules/` und `web-ui/dist/` ergänzen

**Schnittstellen (liefert, alle aus `nachrichten.js` exportiert):**
- `verlaufInZeitfolge(verlaufNeuesteZuerst: Nachricht[]) → Nachricht[]` — neue Liste, älteste zuerst
- `enthaeltNachricht(liste: Nachricht[], id: string) → boolean`
- `fuegeNachrichtHinzu(liste: Nachricht[], neue: Nachricht) → Nachricht[]` — gibt bei bekannter `id`
  **dieselbe** Liste zurück, sonst eine **neue** Liste mit `neue` am Ende (React erkennt Änderungen
  nur an einer neuen Liste)
- `letzteId(liste: Nachricht[]) → string | null`
- `darfSenden(name: string, text: string) → boolean` — `false`, wenn eines nach `trim()` leer ist
- `Nachricht` = `{ id, roomId, sender, text, sentAt }` wie vom `chat-service`

- [x] **Schritt 1: Gerüst anlegen** — `npm install react react-dom` und
  `npm install -D vite @vitejs/plugin-react vitest` in `web-ui/`; `npm run build` → `dist/` entsteht
- [x] **Schritt 2: Tests schreiben** (`nachrichten.test.js`), mit `a = {id:"a",…}`, `b`, `c`:
  - `verlaufInZeitfolge([c, b, a])` ergibt `[a, b, c]`; die Eingabe bleibt `[c, b, a]`
  - `fuegeNachrichtHinzu([a, b], c)` ergibt `[a, b, c]` und ist nicht dieselbe Liste wie die Eingabe
  - `fuegeNachrichtHinzu([a, b], {...a})` ist **dieselbe** Liste (`toBe`)
  - `letzteId([a, b])` ist `"b"`, `letzteId([])` ist `null`
  - `darfSenden("denis", "hallo")` true; `darfSenden("   ", "hallo")` false; `darfSenden("denis", "  ")` false
- [x] **Schritt 3: Tests laufen lassen** — `npm test` → FAIL (Funktionen fehlen)
- [x] **Schritt 4: `nachrichten.js` umsetzen** — nur `for`-Schleifen, keine `map`/`filter`/`reverse`-Ketten
- [x] **Schritt 5: Tests grün** — `npm test` → alle PASS; `npm run build` → ohne Fehler
- [x] **Schritt 6: Fragen, dann Commit** `git commit -m "feat(web-ui): Grundgerüst und Nachrichten-Hilfsfunktionen"`

**Geprüft und korrigiert:** Versionen: React 19, Vite 8, Vitest 5. Nachfragen alle richtig:
`reverse()` würde die Server-Liste verändern (Mutation), die Schleife baut eine neue; `push` auf
derselben Liste gibt dieselbe Referenz zurück, React zeichnet dann nicht neu; Doppelte trotz
`fuegeNachrichtHinzu`, wenn dieselbe Nachricht mit anderer `id` kommt. Ergänzt: Das passiert bei
uns real, wenn nach verlorener Antwort nochmals gesendet wird (S7), weil der Server eine neue UUID
vergibt. Übung `darfSenden` auf Wunsch von Claude gelöst und Zeile für Zeile erklärt.

---

### Task 3: API-Zugriff und Oberfläche (ohne Live)

- **Ziel:** Name eingeben, Raum wählen, Nachrichten anzeigen, Senden mit Fehlerbehandlung (S6, S7).
- **Warum an dieser Stelle:** Senden und Anzeigen müssen stehen, bevor der Stream etwas anzeigen kann.
- **Auftrag an die KI:** «Schreibe `chatApi.js` mit `fetch` und die Komponenten `RaumAuswahl`,
  `NachrichtenListe`, `EingabeZeile`. Text nur als `{nachricht.text}`, Eingabefeld nur nach Erfolg leeren.»

**Dateien:**
- Neu: `web-ui/src/chatApi.js`, `web-ui/src/chatApi.test.js`, `web-ui/src/RaumAuswahl.jsx`,
  `web-ui/src/NachrichtenListe.jsx`, `web-ui/src/EingabeZeile.jsx`
- Ändern: `web-ui/src/App.jsx`, `web-ui/src/style.css`

**Schnittstellen:**
- Nutzt: `verlaufInZeitfolge`, `darfSenden` aus Task 2
- Liefert (`chatApi.js`):
  - `ladeVerlauf(raum: string) → Promise<Nachricht[]>` — `GET /api/messages?roomId=<raum>&limit=50`,
    gibt die Liste **älteste zuerst** zurück, wirft `Error`, wenn `!antwort.ok`
  - `sendeNachricht(raum, name, text) → Promise<Nachricht>` — `POST /api/messages` mit JSON
    `{roomId, sender, text}`, wirft `Error`, wenn `antwort.status !== 202`
  - `streamAdresse(raum: string, letzteId: string | null) → string` —
    `/api/stream?roomId=<raum>` und, wenn `letzteId` nicht `null`, `&lastEventId=<id>`;
    beide Werte mit `encodeURIComponent`
- Komponenten:
  - `RaumAuswahl({ raeume, aktuellerRaum, beiWahl })` — ein Knopf pro Raum, der aktuelle ist markiert
  - `NachrichtenListe({ nachrichten })` — `<ul>`, pro Nachricht Absender, Uhrzeit, `{nachricht.text}`; `key` = `id`
  - `EingabeZeile({ name, raum })` — eigener Zustand `text`, `fehlermeldung`, `sendetGerade`;
    Knopf gesperrt, solange `sendetGerade` oder `!darfSenden(name, text)`; Enter sendet;
    fügt die gesendete Nachricht **nicht** selbst in die Liste ein (sie kommt über den Stream)
  - `App` — Zustand `name`, `raum` (Start `allgemein`), `nachrichten`; `RAEUME = ["allgemein", "m321", "pause"]`

- [x] **Schritt 1: Tests schreiben** (`chatApi.test.js`, `fetch` mit `vi.stubGlobal` ersetzt):
  - `streamAdresse("allgemein", null)` ist `"/api/stream?roomId=allgemein"`
  - `streamAdresse("a b", "x-1")` ist `"/api/stream?roomId=a%20b&lastEventId=x-1"`
  - `ladeVerlauf("m321")` ruft `fetch("/api/messages?roomId=m321&limit=50")` und dreht `[c, b, a]` zu `[a, b, c]`
  - `sendeNachricht(...)` mit Antwort-Status 400 wirft; mit 500 wirft; mit 202 gibt den JSON-Körper zurück
  - `sendeNachricht(...)`, wenn `fetch` selbst wirft (Server weg) → wirft weiter
- [x] **Schritt 2: Tests laufen lassen** → FAIL
- [x] **Schritt 3: `chatApi.js` umsetzen**, dann **Tests grün** (`npm test`)
- [x] **Schritt 4: Komponenten und `App` umsetzen.** `App` lädt in diesem Task den Verlauf noch
  mit einem einfachen `useEffect` auf `raum` (wird in Task 4 durch die Live-Verbindung ersetzt).
- [x] **Schritt 5: Bauen** — `npm run build` → ohne Fehler; `npm test` → PASS
- [x] **Schritt 6: Fragen, dann Commit** `git commit -m "feat(web-ui): Senden, Verlauf und Raumwahl"`

**Geprüft und korrigiert:** Nachfragen richtig beantwortet: `fetch` wirft bei 500 nicht, nur bei
Netzwerkfehler, darum Status selbst prüfen; ohne `sendetGerade` zwei POSTs mit zwei ids, die
`fuegeNachrichtHinzu` nicht als doppelt erkennt; `<b>fett</b>` erscheint wörtlich, entschieden
durch `{nachricht.text}`. Der vorläufige Verlaufs-`useEffect` in `App` nutzt `.then/.catch`; er wird
in Task 4 ersetzt.

---

### Task 4: Live-Verbindung mit Raumwechsel und Neuverbindung

- **Ziel:** Nachrichten kommen live an (S2), Raumwechsel schliesst den alten Stream (S4), nach einem
  Abbruch verbindet die App selbst neu, ohne Doppelte (S5), Verlauf und Stream ohne Lücke (S3).
- **Warum an dieser Stelle:** Das ist der heikelste Teil; er baut auf `chatApi` und `nachrichten`
  auf und wird als reines JavaScript getestet, bevor ihn `App` benutzt.
- **Auftrag an die KI:** «Schreibe `starteLiveVerbindung` in `liveVerbindung.js`: Verlauf laden,
  dann `EventSource` mit `lastEventId` öffnen, bei endgültigem Abbruch nach 2000 ms neu verbinden,
  und eine Stopp-Funktion zurückgeben, die alles schliesst. Binde sie in `App` über `useEffect` ein.»

**Dateien:**
- Neu: `web-ui/src/liveVerbindung.js`, `web-ui/src/liveVerbindung.test.js`
- Ändern: `web-ui/src/App.jsx`

**Schnittstellen:**
- Nutzt: `ladeVerlauf`, `streamAdresse` (Task 3); `letzteId` (Task 2)
- Liefert: `starteLiveVerbindung(raum: string, beiVerlauf: (Nachricht[]) => void,
  beiNachricht: (Nachricht) => void) → stoppe: () => void`

Ablauf, den Test und Code festhalten:
1. `ladeVerlauf(raum)`; bei Erfolg `beiVerlauf(liste)` und `letzteBekannteId = letzteId(liste)`;
   bei Fehler `beiVerlauf([])` und `letzteBekannteId = null`.
2. Wurde inzwischen `stoppe()` aufgerufen → nichts öffnen.
3. `new EventSource(streamAdresse(raum, letzteBekannteId))`; `onmessage`: `JSON.parse(ereignis.data)`,
   `letzteBekannteId = nachricht.id`, `beiNachricht(nachricht)`.
4. `onerror`: nur wenn `quelle.readyState === EventSource.CLOSED` (Browser hat aufgegeben) →
   `setTimeout(verbinde, 2000)`. Sonst nichts tun, der Browser verbindet selbst neu.
5. `stoppe()`: Merker setzen, `quelle.close()`, `clearTimeout(...)`.

In `App`: `useEffect` mit Abhängigkeit `[raum]`: Liste leeren, `starteLiveVerbindung(raum,
beiVerlauf, beiNachricht)` aufrufen und die Stopp-Funktion als Aufräumfunktion zurückgeben.
`beiNachricht` ruft `setzeNachrichten(function (alte) { return fuegeNachrichtHinzu(alte, neue); })`.

- [x] **Schritt 1: Tests schreiben** (`liveVerbindung.test.js`, mit einer kleinen Klasse
  `FalscheEventSource` über `vi.stubGlobal` (mit `static CLOSED = 2`, Feldern `url`, `readyState`,
  `onmessage`, `onerror` und einer `close()`, die sich den Aufruf merkt), die jede erzeugte Instanz in einer Liste merkt, und
  `vi.useFakeTimers()`; `ladeVerlauf` per `vi.mock("./chatApi.js")`):
  - `oeffnetStreamMitIdDerNeuestenVerlaufsnachricht`: Verlauf `[a, b]` → eine Quelle mit Adresse
    `/api/stream?roomId=allgemein&lastEventId=b`; `beiVerlauf` mit `[a, b]` aufgerufen
  - `ohneVerlaufOhneLastEventId`: `ladeVerlauf` wirft → Quelle mit `/api/stream?roomId=allgemein`, `beiVerlauf([])`
  - `nachrichtWirdWeitergegeben`: `onmessage({data: JSON.stringify(c)})` → `beiNachricht` mit `c`
  - `stoppeSchliesstStream`: nach `stoppe()` ist `close()` der Quelle aufgerufen
  - `stoppeVorEndeDesVerlaufsOeffnetNichts`: `stoppe()` vor dem Auflösen von `ladeVerlauf` → 0 Quellen
  - `verbindetNachAufgebenMitLetzterIdNeu`: nach Nachricht `c`, `readyState = 2`, `onerror()`,
    1999 ms → noch 1 Quelle; 2000 ms → 2. Quelle mit `…&lastEventId=c`
  - `keinNeuverbindenWennBrowserSelbstVerbindet`: `readyState = 0`, `onerror()`, 5000 ms → weiterhin 1 Quelle
  - `keinNeuverbindenNachStoppe`: `readyState = 2`, `onerror()`, `stoppe()`, 5000 ms → 1 Quelle
- [x] **Schritt 2: Tests laufen lassen** → FAIL
- [x] **Schritt 3: `liveVerbindung.js` umsetzen** → `npm test` PASS
- [x] **Schritt 4: `App.jsx` umstellen** (einfachen Verlaufs-`useEffect` aus Task 3 ersetzen) →
  `npm run build` ohne Fehler
- [x] **Schritt 5: Fragen, dann Commit** `git commit -m "feat(web-ui): Live-Verbindung mit Raumwechsel und Neuverbindung"`

**Geprüft und korrigiert:** Gegenprobe: Ohne `readyState`-Prüfung wird
`keinNeuverbindenWennBrowserSelbstVerbindet` rot, ohne `gestoppt`-Prüfung nach dem Verlauf
`stoppeVorEndeDesVerlaufsOeffnetNichts`. Nachfragen: S4-Kette richtig (`return stoppe` → React ruft
beim Raumwechsel auf → `quelle.close()`). Präzisiert: Neuverbinden bei jedem `onerror` gäbe zwei
offene Verbindungen; doppelt *angezeigt* würde dank `fuegeNachrichtHinzu` nichts. Ergänzt: Ohne
`gestoppt`-Prüfung bliebe ein Stream des alten Raums offen, den niemand mehr schliesst, weil
`quelle` beim `stoppe()` noch `null` war.

---

### Task 5: Gateway mit nginx im Docker-Stack

- **Ziel:** `http://localhost:8080` liefert die App aus und leitet `/api/…` und den Stream richtig
  weiter (S1, Proxy-Regeln).
- **Warum an dieser Stelle:** Erst jetzt gibt es eine fertige App zum Ausliefern.
- **Auftrag an die KI:** «Schreibe `gateway/nginx.conf` und ein zweistufiges `gateway/Dockerfile`
  und hänge den Dienst `gateway` mit Port `8080:8080` in `docker-compose.yml` ein. Proxy-Regeln
  genau nach Spezifikation, Abschnitt 5.»

**Dateien:**
- Neu: `gateway/nginx.conf`, `gateway/Dockerfile`, `web-ui/.dockerignore` (`node_modules`, `dist`)
- Ändern: `docker-compose.yml` (Dienst `gateway`: `build.context: .`, `dockerfile: gateway/Dockerfile`,
  `ports: ["8080:8080"]`, `depends_on: chat-service`, `networks: chat-net`; Kopfkommentar anpassen),
  `README.md` (Zeilen `gateway` und Web-UI: «Bewertung 3»; Startanleitung mit `http://localhost:8080`)

Festgelegte Werte in `nginx.conf`:
- `listen 8080;` · `resolver 127.0.0.11 valid=10s;` · `set $chat_service http://chat-service:8080;`
- `location /` → `root /usr/share/nginx/html; try_files $uri /index.html;`
- `location /api/stream` → `proxy_pass $chat_service;` `proxy_http_version 1.1;`
  `proxy_set_header Connection "";` `proxy_buffering off;` `proxy_cache off;` `proxy_read_timeout 1h;`
- `location /api/` → `proxy_pass $chat_service;`
- Jede Regel mit einem Kommentar, **warum** sie da ist.

Dockerfile: Stufe 1 `node:22-alpine`, `npm ci`, `npm run build` in `web-ui/`;
Stufe 2 `nginx:alpine`, kopiert `dist/` nach `/usr/share/nginx/html` und `nginx.conf` nach
`/etc/nginx/conf.d/default.conf`.

- [x] **Schritt 1: Dateien schreiben**
- [x] **Schritt 2: Stack bauen** — `docker compose up -d --build` → alle Dienste `running`;
  `docker compose ps` zeigt nur beim `gateway` `0.0.0.0:8080->8080/tcp`
- [x] **Schritt 3: Prüfen mit curl**
  - `curl -s http://localhost:8080/ | grep -c "<div id=\"root\">"` → `1`
  - `curl -s -X POST http://localhost:8080/api/messages -H "Content-Type: application/json" -d '{"roomId":"allgemein","sender":"curl","text":"hallo"}'` → JSON mit `id`
  - `curl -s -N --max-time 3 "http://localhost:8080/api/stream?roomId=allgemein"` → zeigt sofort `:connected`
- [x] **Schritt 4: Fragen, dann Commit** `git commit -m "feat(gateway): nginx liefert web-ui aus und leitet an chat-service weiter"`

**Geprüft und korrigiert:** Korrigiert: `.dockerignore` liegt in der Repo-Wurzel statt in `web-ui/`,
weil der Build-Kontext `.` ist; sonst kämen Windows-`node_modules` ins Image. curl-Prüfungen alle
wie erwartet, zusätzlich Live-Zustellung durch nginx nachgewiesen (`id:`/`data:` am Stream).
Nachfragen richtig: kein CORS, weil gleicher Ursprung und nginx → chat-service Server-zu-Server;
ohne `proxy_buffering off` kommen Events verspätet oder nie; ohne `proxy_read_timeout` alle 60 s
Neuverbindung. Ergänzt: Diese Neuverbindung macht der Browser selbst mit `Last-Event-ID`, es geht
nichts verloren.

---

### Task 6: Gesamtabnahme S1–S8 und Tag

- **Ziel:** Alle Abnahmekriterien aus Spezifikation Abschnitt 6 im Browser mit zwei Fenstern
  nachweisen, Plan nachführen, Tag setzen.
- **Warum zuletzt:** Raumwechsel, Neustart und zwei Fenster lassen sich nur am echten Stack zeigen.
- **Auftrag an die KI:** «Führe S1 bis S8 aus der Spezifikation nacheinander aus, behebe Fehler und
  trage das Ergebnis ein.»

- [x] **Schritt 1:** `mvn clean test` (Wurzel) → BUILD SUCCESS; `npm test` in `web-ui/` → PASS (S8)
- [x] **Schritt 2:** S1–S7 nach Spezifikation Abschnitt 6 im Browser; zusätzlich Doppelklick auf
  «Senden» → Nachricht erscheint genau einmal (Review-Fokus 4)
- [x] **Schritt 3:** `CLAUDE.md`-Durchsicht von `web-ui/src/`, `gateway/` und `StreamController` (S8)
- [x] **Schritt 4:** «Geprüft und korrigiert» in allen Tasks ausgefüllt; Fragen, dann Commit
- [x] **Schritt 5:** Erst nach ausdrücklichem OK der lernenden Person: `git tag bewertung-3` und
  `git push origin main --tags`

**Geprüft und korrigiert:** `mvn clean test` 12/12, `npm test` 25/25 grün. Mit curl am Stack: nur
`gateway` mit Host-Port, keine CORS-Konfiguration, `?lastEventId=` durch den Gateway liefert genau
die verpassten Nachrichten; bei gestopptem `chat-service` antwortet der Gateway nach ca. 4 s
(DNS-Suche) mit 502. S2–S7 im Browser mit zwei Fenstern von der lernenden Person bestätigt (Chrome-
Automation war nicht verbunden). `CLAUDE.md`-Durchsicht ohne Befund. Nachfragen: Neuverbindung nach
Neustart richtig dem eigenen Code zugeordnet (502 → `CLOSED` → `setTimeout`). Korrigiert: Der
`chat-service` schreibt **nicht** in die Datenbank, er publiziert auf `chat.messages`; gespeichert
wird über `chat.persist` im `batch-writer`, live über `chat.live.<id>` → `LiveMessageListener` →
`StreamBroker`. Korrigiert: Lokales Einfügen ergäbe keine Doppelten (gleiche `id`); der Grund ist
ein einziger Weg in die Liste, damit man sieht, was wirklich durchs System lief.
Bewusst offen (klein): leerer Raum ohne `lastEventId`, Fehlermeldung bleibt nach Raumwechsel,
kein automatisches Scrollen.

**Nachtest vom 15.12.2026:** `mvn clean test` 15/15, `npm test` 25/25 grün; S1–S7 und die
Lastszenarien aus Bewertung 1 und 2 am echten Stack geprüft. Drei Fehler gefunden und behoben:
Name oder Raum über 100 Zeichen bekam 202, landete aber in `chat.dlq` (jetzt 400); direkt nach
einem Stopp des `chat-service` hing das Senden 60 s (jetzt `proxy_connect_timeout 3s`); der
RabbitMQ-Healthcheck meldete «gesund», bevor Port 5672 offen war (jetzt `check_port_listener`).
Nachfragen: Verbindungs-Timeout gilt nur beim Aufbauen, beim offenen Stream zählt
`proxy_read_timeout` (richtig); Healthcheck meldete zu früh «healthy» (richtig). Korrigiert: Ein
Datenbankfehler käme **nicht** als 500 zum Client, weil der `chat-service` nicht in die Datenbank
schreibt. Der Fehler entsteht erst später im `batch-writer`, der Client hat dann schon sein 202.

**Zweiter Nachtest vom 15.12.2026:** `mvn clean test` 17/17, `npm test` 26/26 grün; S2–S7 mit zwei
Browserfenstern automatisch geprüft, dazu 1000 Nachrichten über zwei `chat-service`-Instanzen. Die
drei bewusst offenen Punkte aus Task 6 sind erledigt: Neuverbindung im leeren Raum lädt den Verlauf
nochmals, die Fehlermeldung verschwindet beim Raumwechsel, die Liste scrollt zur neuesten Nachricht.
Zusätzlich gefunden und behoben: Bei gestopptem RabbitMQ hing das Senden 60 s (jetzt
`connection-timeout: 3s` im `chat-service`); ein NUL-Zeichen bekam 202, landete aber in `chat.dlq`
(jetzt 400); die Fehlermeldung nannte «Senden fehlgeschlagen» doppelt.

**Dritter Nachtest vom 18.12.2026:** `mvn clean test` 17/17, `npm test` 26/26 grün. Am Stack mit
curl: Senden 202, Nachricht kommt im Stream und im Verlauf an; NUL-Zeichen 400, `chat.dlq` leer;
RabbitMQ gestoppt → 500 nach 3,0 s; `chat-service` gestoppt → 502 nach 4 s, nach dem Start wieder 202.
Nachfragen: `useEffect` in `NachrichtenListe` scrollt erst, wenn die neue Zeile in der Seite steht
(richtig); ohne `[raum]` löscht der Effekt die Meldung nach jedem Rendern, mit `[]` nur einmal beim
Start (richtig). Korrigiert: Bei `verbindeNeu` wurde der Verlauf schon geladen, er war nur leer;
`letzteBekannteId` ist `null`, weil der Raum leer war. Ohne erneutes Laden fehlten die Nachrichten,
die während des Abbruchs geschrieben wurden.
