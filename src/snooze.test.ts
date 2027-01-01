import { describe as suite, expect, it } from "vitest";
import { choices, describe, onDate, stamp } from "./snooze";

// 2027-01-01 is a Friday
const day = (d: number, h = 10, min = 30) => new Date(2027, 0, d, h, min);
const ids = (now: Date) => choices(now).map((c) => c.id);
const at = (now: Date, id: string) => {
  const c = choices(now).find((x) => x.id === id);
  return c?.at ? stamp(c.at) : null;
};

suite("choices", () => {
  it("on a Wednesday: later, tomorrow, the weekend, next week, a date", () => {
    const now = day(6); // Wed 6 Jan
    expect(ids(now)).toEqual(["later", "tomorrow", "weekend", "week", "date"]);
    expect(at(now, "later")).toBe("2027-01-06T13:30");
    expect(at(now, "tomorrow")).toBe("2027-01-07T08:00");
    expect(at(now, "weekend")).toBe("2027-01-09T08:00");
    expect(at(now, "week")).toBe("2027-01-11T08:00");
  });

  it("later today is always three hours, even past midnight", () => {
    expect(at(day(6, 23, 0), "later")).toBe("2027-01-07T02:00");
    expect(at(day(6, 5, 15), "later")).toBe("2027-01-06T08:15");
  });

  it("are the same every day, also when two of them are the same day", () => {
    for (let d = 1; d <= 7; d++) expect(ids(day(d))).toEqual(["later", "tomorrow", "weekend", "week", "date"]);
    expect(at(day(1), "weekend")).toBe("2027-01-02T08:00"); // Friday: Saturday
    expect(at(day(2), "weekend")).toBe("2027-01-03T08:00"); // Saturday: Sunday
    expect(at(day(3), "weekend")).toBe("2027-01-09T08:00"); // Sunday: the next Saturday
    expect([1, 2, 3].map((d) => choices(day(d))[2].name)).toEqual(["This weekend", "This weekend", "Next weekend"]);
    for (const d of [1, 2, 3]) expect(at(day(d), "week")).toBe("2027-01-04T08:00");
  });

  it("on a Monday, next week is the Monday after", () => {
    expect(at(day(4), "week")).toBe("2027-01-11T08:00");
    expect(at(day(4), "weekend")).toBe("2027-01-09T08:00");
  });
});

suite("onDate", () => {
  it("is 08:00 on the day, and refuses what isn't a day", () => {
    expect(stamp(onDate("2027-02-14")!)).toBe("2027-02-14T08:00");
    expect(onDate("2027-02-30")).toBeNull();
    expect(onDate("tomorrow")).toBeNull();
    expect(onDate("")).toBeNull();
  });
});

suite("describe", () => {
  const now = day(6);
  it("says when it comes back", () => {
    expect(describe("2027-01-06T13:30", now)).toBe("Today 13:30");
    expect(describe("2027-01-07T08:00", now)).toBe("Tomorrow 08:00");
    expect(describe("2027-01-09T08:00", now)).toBe("Sat 08:00");
    expect(describe("2027-01-11T08:00", now)).toBe("Mon 08:00");
    expect(describe("2027-01-14T08:00", now)).toBe("Thu 14 Jan 08:00");
    expect(describe("2028-01-11T08:00", now)).toMatch(/2028 08:00$/);
    expect(describe("nonsense", now)).toBe("nonsense");
  });
});
