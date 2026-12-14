import { afterEach, describe, expect, test, vi } from "vitest";
import { ladeVerlauf, sendeNachricht, streamAdresse } from "./chatApi.js";

const a = { id: "a", roomId: "m321", sender: "anna", text: "eins", sentAt: "2026-12-14T10:00:00Z" };
const b = { id: "b", roomId: "m321", sender: "ben", text: "zwei", sentAt: "2026-12-14T10:00:01Z" };
const c = { id: "c", roomId: "m321", sender: "anna", text: "drei", sentAt: "2026-12-14T10:00:02Z" };

// Baut eine falsche Server-Antwort mit Status und JSON-Körper, so wie fetch sie liefern würde.
function falscheAntwort(status, koerper) {
  return {
    ok: status >= 200 && status < 300,
    status: status,
    json: async () => koerper,
  };
}

// Nach jedem Test wird das echte fetch wiederhergestellt.
afterEach(() => {
  vi.unstubAllGlobals();
});

describe("streamAdresse", () => {
  test("ohne letzte id nur mit Raum", () => {
    expect(streamAdresse("allgemein", null)).toBe("/api/stream?roomId=allgemein");
  });

  test("mit letzter id und kodierten Sonderzeichen", () => {
    expect(streamAdresse("a b", "x-1")).toBe("/api/stream?roomId=a%20b&lastEventId=x-1");
  });
});

describe("ladeVerlauf", () => {
  test("fragt die letzten 50 an und liefert älteste zuerst", async () => {
    const falschesFetch = vi.fn(async () => falscheAntwort(200, [c, b, a]));
    vi.stubGlobal("fetch", falschesFetch);

    const verlauf = await ladeVerlauf("m321");

    expect(falschesFetch).toHaveBeenCalledWith("/api/messages?roomId=m321&limit=50");
    expect(verlauf).toEqual([a, b, c]);
  });

  test("wirft bei einer Fehlerantwort", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => falscheAntwort(500, null)));

    await expect(ladeVerlauf("m321")).rejects.toThrow();
  });
});

describe("sendeNachricht", () => {
  test("schickt roomId, sender und text als JSON und liefert die angenommene Nachricht", async () => {
    const falschesFetch = vi.fn(async () => falscheAntwort(202, a));
    vi.stubGlobal("fetch", falschesFetch);

    const angenommen = await sendeNachricht("m321", "anna", "eins");

    expect(angenommen).toEqual(a);
    const aufruf = falschesFetch.mock.calls[0];
    expect(aufruf[0]).toBe("/api/messages");
    expect(aufruf[1].method).toBe("POST");
    expect(JSON.parse(aufruf[1].body)).toEqual({ roomId: "m321", sender: "anna", text: "eins" });
  });

  test("wirft bei 400", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => falscheAntwort(400, null)));

    await expect(sendeNachricht("m321", "anna", "eins")).rejects.toThrow();
  });

  test("wirft bei 500", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => falscheAntwort(500, null)));

    await expect(sendeNachricht("m321", "anna", "eins")).rejects.toThrow();
  });

  test("wirft weiter, wenn der Server gar nicht erreichbar ist", async () => {
    const netzFehler = new TypeError("Failed to fetch");
    vi.stubGlobal("fetch", vi.fn(async () => { throw netzFehler; }));

    await expect(sendeNachricht("m321", "anna", "eins")).rejects.toThrow("Failed to fetch");
  });
});
