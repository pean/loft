import { describe, expect, it } from "vitest";
import { groupColors, grouped, listDate } from "./format";

describe("listDate", () => {
  const now = new Date(2026, 11, 17, 9, 30); // Thu Dec 17 2026

  it("shows the time today", () => {
    expect(listDate(new Date(2026, 11, 17, 8, 5).getTime(), now)).toBe("08:05");
  });
  it("says Yesterday", () => {
    expect(listDate(new Date(2026, 11, 16, 23, 59).getTime(), now)).toBe("Yesterday");
  });
  it("shows the weekday within a week", () => {
    expect(listDate(new Date(2026, 11, 14, 12).getTime(), now)).toBe("Mon");
  });
  it("shows month and day further back", () => {
    expect(listDate(new Date(2026, 11, 1, 12).getTime(), now)).toBe("Dec 1");
  });
  it("adds the year for other years", () => {
    expect(listDate(new Date(2025, 5, 3, 12).getTime(), now)).toBe("Jun 3, 2025");
  });
});

describe("groups", () => {
  it("colours groups in config order", () => {
    const c = groupColors(["Work", "Personal", "Work"]);
    expect([...c.keys()]).toEqual(["Work", "Personal"]);
    expect(c.get("Work")).toBe("#f5c2e7");
  });
  it("groups accounts keeping order", () => {
    const g = grouped([{ group: "Work", n: 1 }, { group: "Personal", n: 2 }, { group: "Work", n: 3 }]);
    expect(g.map((x) => [x.group, x.accounts.map((a) => a.n)])).toEqual([["Work", [1, 3]], ["Personal", [2]]]);
  });
});
