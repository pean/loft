// Triage on the lists in the query cache: a change shows on screen at once
// and can be taken back if Gmail refuses it or the user undoes it.
import type { QueryClient, QueryKey } from "@tanstack/react-query";
import type { Inbox, Thread } from "./api";
import { applyFlags, inverse, key, remove, removesFrom, restore, SNOOZED, type Op } from "./inbox";

/** A row that left a list, and where it was, so undo can put it back. */
export interface Removed {
  qkey: QueryKey;
  thread: Thread;
  index: number;
}

/** Conversations that one op applies to alike, with what left the lists. */
export interface Part {
  targets: Thread[];
  op: Op;
  removed: Removed[];
}

export interface Undo {
  targets: Thread[];
  parts: Part[];
  verb: string;
}

export const sameKey = (a: QueryKey, b: QueryKey) => JSON.stringify(a) === JSON.stringify(b);

/** Every list in the cache that a change can touch, with the label it shows. */
function lists(qc: QueryClient): { qkey: QueryKey; label: string; account?: string }[] {
  const out: { qkey: QueryKey; label: string; account?: string }[] = [
    { qkey: ["inbox"], label: "INBOX" },
    { qkey: ["starred"], label: "STARRED" },
    { qkey: ["snoozed"], label: SNOOZED },
  ];
  for (const [qkey] of qc.getQueriesData<Thread[]>({ queryKey: ["label"] })) {
    out.push({ qkey, account: qkey[1] as string, label: qkey[2] as string });
  }
  // search results stay through archive and labels, like in Gmail; only delete takes them out
  for (const [qkey] of qc.getQueriesData<Inbox>({ queryKey: ["search"] })) out.push({ qkey, label: "" });
  return out;
}

const inboxShaped = (qkey: QueryKey) => ["inbox", "starred", "snoozed", "search"].includes(qkey[0] as string);
const getList = (qc: QueryClient, qkey: QueryKey): Thread[] | undefined =>
  inboxShaped(qkey) ? qc.getQueryData<Inbox>(qkey)?.threads : qc.getQueryData<Thread[]>(qkey);
const setList = (qc: QueryClient, qkey: QueryKey, list: Thread[]) =>
  inboxShaped(qkey)
    ? qc.setQueryData<Inbox>(qkey, (old) => (old ? { ...old, threads: list } : old))
    : qc.setQueryData<Thread[]>(qkey, list);

/** Applies a change to the lists on screen; returns what left which list. */
export function applyLocal(qc: QueryClient, targets: Thread[], op: Op): Removed[] {
  const removed: Removed[] = [];
  for (const l of lists(qc)) {
    let list = getList(qc, l.qkey);
    if (!list) continue;
    for (const t of targets) {
      if (removesFrom(op, l.label, t) && (!l.account || l.account === t.account)) {
        const r = remove(list, t);
        if (r.index >= 0) {
          removed.push({ qkey: l.qkey, thread: list[r.index], index: r.index });
          list = r.list;
        }
      } else {
        list = list.map((x) => (key(x) === key(t) ? applyFlags(x, op) : x));
      }
    }
    setList(qc, l.qkey, list);
  }
  return removed;
}

/** Takes a change back off the lists on screen. */
export function revertLocal(qc: QueryClient, targets: Thread[], op: Op, removed: Removed[]) {
  const inv = inverse(op);
  const want = new Set(targets.map(key));
  for (const l of lists(qc)) {
    const list = getList(qc, l.qkey);
    if (list) setList(qc, l.qkey, list.map((x) => (want.has(key(x)) ? applyFlags(x, inv) : x)));
  }
  for (const r of [...removed].reverse()) {
    setList(qc, r.qkey, restore(getList(qc, r.qkey) ?? [], r.thread, r.index));
  }
}
