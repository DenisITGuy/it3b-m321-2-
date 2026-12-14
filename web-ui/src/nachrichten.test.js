import { describe, expect, test } from "vitest";
import {
  darfSenden,
  fuegeNachrichtHinzu,
  letzteId,
  verlaufInZeitfolge,
} from "./nachrichten.js";

// Drei Beispielnachrichten in der Reihenfolge, in der sie gesendet wurden: a zuerst, c zuletzt.
const a = { id: "a", roomId: "allgemein", sender: "anna", text: "eins", sentAt: "2026-12-14T10:00:00Z" };
const b = { id: "b", roomId: "allgemein", sender: "ben", text: "zwei", sentAt: "2026-12-14T10:00:01Z" };
const c = { id: "c", roomId: "allgemein", sender: "anna", text: "drei", sentAt: "2026-12-14T10:00:02Z" };

describe("verlaufInZeitfolge", () => {
  // Der chat-service liefert den Verlauf neueste zuerst; angezeigt wird älteste oben.
  test("dreht den Verlauf in die Zeitfolge", () => {
    const vomServer = [c, b, a];

    const ergebnis = verlaufInZeitfolge(vomServer);

    expect(ergebnis).toEqual([a, b, c]);
  });

  test("lässt die Liste vom Server unverändert", () => {
    const vomServer = [c, b, a];

    verlaufInZeitfolge(vomServer);

    expect(vomServer).toEqual([c, b, a]);
  });
});

describe("fuegeNachrichtHinzu", () => {
  test("hängt eine neue Nachricht hinten an, in einer neuen Liste", () => {
    const vorher = [a, b];

    const nachher = fuegeNachrichtHinzu(vorher, c);

    expect(nachher).toEqual([a, b, c]);
    expect(nachher).not.toBe(vorher);
  });

  // Gleiche id heisst: dieselbe Nachricht kommt ein zweites Mal (z. B. nach einer Neuverbindung).
  test("gibt bei bekannter id dieselbe Liste zurück", () => {
    const vorher = [a, b];
    const nochmalA = { ...a };

    const nachher = fuegeNachrichtHinzu(vorher, nochmalA);

    expect(nachher).toBe(vorher);
  });
});

describe("letzteId", () => {
  test("liefert die id der letzten Nachricht", () => {
    expect(letzteId([a, b])).toBe("b");
  });

  test("liefert null für eine leere Liste", () => {
    expect(letzteId([])).toBeNull();
  });
});

describe("darfSenden", () => {
  test("erlaubt Name und Text", () => {
    expect(darfSenden("denis", "hallo")).toBe(true);
  });

  test("verbietet einen Namen nur aus Leerzeichen", () => {
    expect(darfSenden("   ", "hallo")).toBe(false);
  });

  test("verbietet einen Text nur aus Leerzeichen", () => {
    expect(darfSenden("denis", "  ")).toBe(false);
  });
});
