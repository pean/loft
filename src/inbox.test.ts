import { describe, expect, it } from "vitest";
import type { Thread } from "./api";
import type { Op } from "./inbox";
import { applyFlags, findLabel, inverse, key, labelBinding, moveOp, remove, removesFrom, restore, selectAfterRemove, visible } from "./inbox";

const t = (id: string, account = "a@x"): Thread => ({
  id, account, from: "", fromEmail: "", subject: id, snippet: "", date: 0, count: 1, unread: false, starred: false, draft: false,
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
  const t = { id: "t", account: "a", from: "", fromEmail: "", subject: "", snippet: "", date: 0, count: 1, unread: true, starred: false, draft: false };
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
  it("finds labels and builds bindings", () => {
    expect(findLabel([{ name: "Receipts" }], " receipts")).toEqual({ name: "Receipts" });
    expect(labelBinding("r")).toBe("Shift+m r");
    expect(labelBinding("R")).toBe("Shift+m Shift+r");
  });
});
