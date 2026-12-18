import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import { ladeVerlauf } from "./chatApi.js";
import { starteLiveVerbindung } from "./liveVerbindung.js";

// ladeVerlauf geht sonst übers Netz. Wir ersetzen nur diese eine Funktion und behalten den Rest
// von chatApi.js (vor allem streamAdresse) echt.
vi.mock("./chatApi.js", async (originalLaden) => {
  const original = await originalLaden();
  return { ...original, ladeVerlauf: vi.fn() };
});

const a = { id: "a", roomId: "allgemein", sender: "anna", text: "eins", sentAt: "2026-12-14T10:00:00Z" };
const b = { id: "b", roomId: "allgemein", sender: "ben", text: "zwei", sentAt: "2026-12-14T10:00:01Z" };
const c = { id: "c", roomId: "allgemein", sender: "anna", text: "drei", sentAt: "2026-12-14T10:00:02Z" };

// Jede falsche Quelle, die der Code erzeugt, landet hier. So sieht der Test, wie viele Streams
// geöffnet wurden und mit welcher Adresse.
let alleQuellen = [];

// Ersatz für das EventSource des Browsers. Hat dieselben Zustände (0 = verbindet, 1 = offen,
// 2 = endgültig geschlossen) und merkt sich, ob close() aufgerufen wurde.
class FalscheEventSource {
  static CONNECTING = 0;
  static OPEN = 1;
  static CLOSED = 2;

  constructor(url) {
    this.url = url;
    this.readyState = FalscheEventSource.CONNECTING;
    this.onmessage = null;
    this.onerror = null;
    this.geschlossen = false;
    alleQuellen.push(this);
  }

  close() {
    this.geschlossen = true;
    this.readyState = FalscheEventSource.CLOSED;
  }
}

// Lässt alle wartenden Promises (z. B. ladeVerlauf) zu Ende laufen.
async function lassePromisesLaufen() {
  await vi.advanceTimersByTimeAsync(0);
}

beforeEach(() => {
  alleQuellen = [];
  vi.useFakeTimers();
  vi.stubGlobal("EventSource", FalscheEventSource);
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
  vi.mocked(ladeVerlauf).mockReset();
});

describe("starteLiveVerbindung", () => {
  test("öffnet den Stream mit der id der neuesten Verlaufsnachricht", async () => {
    vi.mocked(ladeVerlauf).mockResolvedValue([a, b]);
    const beiVerlauf = vi.fn();

    starteLiveVerbindung("allgemein", beiVerlauf, vi.fn());
    await lassePromisesLaufen();

    expect(beiVerlauf).toHaveBeenCalledWith([a, b]);
    expect(alleQuellen.length).toBe(1);
    expect(alleQuellen[0].url).toBe("/api/stream?roomId=allgemein&lastEventId=b");
  });

  test("öffnet ohne Verlauf den Stream ohne lastEventId", async () => {
    vi.mocked(ladeVerlauf).mockRejectedValue(new Error("Datenbank weg"));
    const beiVerlauf = vi.fn();

    starteLiveVerbindung("allgemein", beiVerlauf, vi.fn());
    await lassePromisesLaufen();

    expect(beiVerlauf).toHaveBeenCalledWith([]);
    expect(alleQuellen.length).toBe(1);
    expect(alleQuellen[0].url).toBe("/api/stream?roomId=allgemein");
  });

  test("gibt eine Nachricht aus dem Stream weiter", async () => {
    vi.mocked(ladeVerlauf).mockResolvedValue([a]);
    const beiNachricht = vi.fn();

    starteLiveVerbindung("allgemein", vi.fn(), beiNachricht);
    await lassePromisesLaufen();
    alleQuellen[0].onmessage({ data: JSON.stringify(c) });

    expect(beiNachricht).toHaveBeenCalledWith(c);
  });

  test("stoppe schliesst den Stream", async () => {
    vi.mocked(ladeVerlauf).mockResolvedValue([a]);

    const stoppe = starteLiveVerbindung("allgemein", vi.fn(), vi.fn());
    await lassePromisesLaufen();
    stoppe();

    expect(alleQuellen[0].geschlossen).toBe(true);
  });

  // Raumwechsel, während der Verlauf des alten Raums noch unterwegs ist.
  test("stoppe vor dem Ende des Verlaufs öffnet keinen Stream", async () => {
    let gibVerlauf = null;
    const wartenderVerlauf = new Promise((erfuellen) => {
      gibVerlauf = erfuellen;
    });
    vi.mocked(ladeVerlauf).mockReturnValue(wartenderVerlauf);
    const beiVerlauf = vi.fn();

    const stoppe = starteLiveVerbindung("allgemein", beiVerlauf, vi.fn());
    stoppe();
    gibVerlauf([a]);
    await lassePromisesLaufen();

    expect(alleQuellen.length).toBe(0);
    expect(beiVerlauf).not.toHaveBeenCalled();
  });

  test("verbindet nach dem Aufgeben des Browsers nach 2000 ms mit der letzten id neu", async () => {
    vi.mocked(ladeVerlauf).mockResolvedValue([a]);

    starteLiveVerbindung("allgemein", vi.fn(), vi.fn());
    await lassePromisesLaufen();
    const ersteQuelle = alleQuellen[0];
    ersteQuelle.onmessage({ data: JSON.stringify(c) });
    ersteQuelle.readyState = FalscheEventSource.CLOSED;
    ersteQuelle.onerror();

    await vi.advanceTimersByTimeAsync(1999);
    expect(alleQuellen.length).toBe(1);

    await vi.advanceTimersByTimeAsync(1);
    expect(alleQuellen.length).toBe(2);
    expect(alleQuellen[1].url).toBe("/api/stream?roomId=allgemein&lastEventId=c");
  });

  // Leerer Raum: Es gibt keine letzte id, also kann der Server nichts nachliefern. Was während des
  // Abbruchs geschrieben wurde, kommt dann nur über den Verlauf.
  test("lädt beim Neuverbinden ohne letzte id den Verlauf nochmals", async () => {
    vi.mocked(ladeVerlauf).mockResolvedValueOnce([]);
    vi.mocked(ladeVerlauf).mockResolvedValueOnce([a]);
    const beiVerlauf = vi.fn();

    starteLiveVerbindung("allgemein", beiVerlauf, vi.fn());
    await lassePromisesLaufen();
    alleQuellen[0].readyState = FalscheEventSource.CLOSED;
    alleQuellen[0].onerror();
    await vi.advanceTimersByTimeAsync(2000);

    expect(beiVerlauf).toHaveBeenLastCalledWith([a]);
    expect(alleQuellen.length).toBe(2);
    expect(alleQuellen[1].url).toBe("/api/stream?roomId=allgemein&lastEventId=a");
  });

  test("verbindet nicht selbst neu, solange der Browser es noch versucht", async () => {
    vi.mocked(ladeVerlauf).mockResolvedValue([a]);

    starteLiveVerbindung("allgemein", vi.fn(), vi.fn());
    await lassePromisesLaufen();
    alleQuellen[0].readyState = FalscheEventSource.CONNECTING;
    alleQuellen[0].onerror();
    await vi.advanceTimersByTimeAsync(5000);

    expect(alleQuellen.length).toBe(1);
  });

  test("verbindet nach stoppe nicht mehr neu", async () => {
    vi.mocked(ladeVerlauf).mockResolvedValue([a]);

    const stoppe = starteLiveVerbindung("allgemein", vi.fn(), vi.fn());
    await lassePromisesLaufen();
    alleQuellen[0].readyState = FalscheEventSource.CLOSED;
    alleQuellen[0].onerror();
    stoppe();
    await vi.advanceTimersByTimeAsync(5000);

    expect(alleQuellen.length).toBe(1);
  });
});
