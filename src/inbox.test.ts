import { describe, expect, it } from "vitest";
import type { Thread } from "./api";
import type { Op } from "./inbox";
import { applyFlags, findLabel, forThread, groupByOp, inverse, key, labelBinding, moveOp, remove, removesFrom, restore, selectAfterRemove, SNOOZED, visible } from "./inbox";

const t = (id: string, account = "a@x"): Thread => ({
  id, account, from: "", fromEmail: "", subject: id, snippet: "", date: 0, count: 1, unread: false, starred: false, draft: false, inbox: true,
});

describe("optimistic triage", () => {
  const list = [t("1"), t("2"), t("3")];

  it("removes and restores in place", () => {
    const r = remove(list, list[1]);
    expect(r.list.map((x) => x.id)).toEqual(["1", "3"]);
    expect(r.index).toBe(1);
    expect(restore(r.list, list[1], r.index).map((x) => x.id)).toEqual(["1", "2", "3"]);
  });

  it("does not restore twice", () => {
    expect(restore(list, list[0], 2)).toBe(list);
  });

  it("selects the next row, or the last", () => {
    const after = remove(list, list[2]).list;
    expect(selectAfterRemove(after, 2)).toBe(key(list[1]));
    expect(selectAfterRemove(remove(list, list[0]).list, 0)).toBe(key(list[1]));
    expect(selectAfterRemove([], 0)).toBeNull();
  });

  it("keys threads per account", () => {
    expect(key(t("1", "a@x"))).not.toBe(key(t("1", "b@x")));
  });

  it("filters to one account", () => {
    expect(visible([t("1", "a@x"), t("2", "b@x")], "b@x").map((x) => x.id)).toEqual(["2"]);
    expect(visible(list, null)).toBe(list);
  });
});

describe("ops", () => {
  const t = { id: "t", account: "a", from: "", fromEmail: "", subject: "", snippet: "", date: 0, count: 1, unread: true, starred: false, draft: false, inbox: true };
  it("inverts and applies", () => {
    const star: Op = { kind: "labels", add: ["STARRED"], remove: [] };
    expect(applyFlags(t, star).starred).toBe(true);
    expect(applyFlags(applyFlags(t, star), inverse(star)).starred).toBe(false);
    expect(removesFrom({ kind: "labels", add: [], remove: ["INBOX"] }, "INBOX")).toBe(true);
    expect(removesFrom({ kind: "labels", add: ["Label_1"], remove: ["INBOX"] }, "Label_1")).toBe(false);
    expect(removesFrom({ kind: "trash", back: false }, "Label_1")).toBe(true);
    expect(inverse({ kind: "trash", back: false })).toEqual({ kind: "trash", back: true });
  });
  it("knows what leaves the archive and the trash", () => {
    expect(removesFrom({ kind: "trash", back: false }, "TRASH")).toBe(false);
    expect(removesFrom({ kind: "trash", back: true }, "TRASH")).toBe(true);
    expect(removesFrom(moveOp("Label_1", "TRASH"), "TRASH")).toBe(true);
    expect(removesFrom(moveOp("INBOX", "ARCHIVE"), "ARCHIVE")).toBe(true);
    expect(removesFrom(moveOp("Label_1", "ARCHIVE"), "ARCHIVE")).toBe(false);
  });
  it("moves out of the list on screen, never out of a label Gmail won't take off", () => {
    expect(moveOp("Label_1", "INBOX")).toEqual({ kind: "labels", add: ["Label_1"], remove: ["INBOX"] });
    expect(moveOp("INBOX", "Label_1")).toEqual({ kind: "labels", add: ["INBOX"], remove: ["Label_1"] });
    expect(moveOp("INBOX", "TRASH")).toEqual({ kind: "labels", add: ["INBOX"], remove: ["TRASH"] });
    expect(moveOp("Label_1", "SENT")).toEqual({ kind: "labels", add: ["Label_1"], remove: ["INBOX"] });
    expect(moveOp("INBOX", "")).toEqual({ kind: "labels", add: ["INBOX"], remove: [] });
  });
  it("leaves the inbox alone for a conversation that isn't in it, so undo doesn't put it there", () => {
    const out = { ...t, inbox: false };
    const archive: Op = { kind: "labels", add: [], remove: ["INBOX"] };
    expect(forThread(archive, t)).toBe(archive);
    expect(forThread(archive, out)).toEqual({ kind: "labels", add: [], remove: [] });
    const move = moveOp("Label_1", "");
    expect(inverse(forThread(move, out))).toEqual({ kind: "labels", add: [], remove: ["Label_1"] });
    expect(groupByOp([t, out], archive).map((g) => g.targets.length)).toEqual([1, 1]);
    expect(applyFlags(out, { kind: "labels", add: ["INBOX"], remove: [] }).inbox).toBe(true);
  });
  it("finds labels and builds bindings", () => {
    expect(findLabel([{ id: "L1", name: "Receipts" }], " receipts")).toEqual({ id: "L1", name: "Receipts" });
    expect(findLabel([], "inbox")).toEqual({ id: "INBOX", name: "Inbox" });
    expect(labelBinding("r")).toBe("Shift+m r");
    expect(labelBinding("R")).toBe("Shift+m Shift+r");
  });
});

describe("snoozed conversations", () => {
  const snoozed = { ...t("s"), inbox: false, snoozed: { label: "Label_9", until: "2027-01-02T08:00" } };

  it("SNOOZED stands for the label the conversation has", () => {
    const op: Op = { kind: "labels", add: ["Label_10"], remove: ["INBOX", SNOOZED] };
    expect(forThread(op, snoozed)).toEqual({ kind: "labels", add: ["Label_10"], remove: ["Label_9"] });
    // an inbox conversation has none: snoozing it is just leaving the inbox
    expect(forThread(op, t("1"))).toEqual({ kind: "labels", add: ["Label_10"], remove: ["INBOX"] });
  });

  it("taking the snooze off takes the row out of Snoozed, and nothing else does", () => {
    const wake = forThread(moveOp("INBOX", SNOOZED), snoozed);
    expect(wake).toEqual({ kind: "labels", add: ["INBOX"], remove: ["Label_9"] });
    expect(removesFrom(wake, SNOOZED, snoozed)).toBe(true);
    expect(removesFrom({ kind: "labels", add: [], remove: ["STARRED"] }, SNOOZED, snoozed)).toBe(false);
    expect(removesFrom({ kind: "trash", back: false }, SNOOZED, snoozed)).toBe(true);
  });

  it("undoing a snooze puts the conversation back in the inbox", () => {
    const op: Op = { kind: "labels", add: ["Label_9"], remove: ["INBOX"] };
    expect(inverse(forThread(op, t("1")))).toEqual({ kind: "labels", add: ["INBOX"], remove: ["Label_9"] });
  });
});
