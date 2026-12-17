import { describe, expect, it } from "vitest";
import type { Thread } from "./api";
import { key, remove, restore, selectAfterRemove, visible } from "./inbox";

const t = (id: string, account = "a@x"): Thread => ({
  id, account, from: "", subject: id, snippet: "", date: 0, count: 1, unread: false, starred: false, draft: false,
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
