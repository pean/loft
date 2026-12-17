// Pure list operations behind optimistic triage and undo.
import type { Thread } from "./api";

export const key = (t: Pick<Thread, "account" | "id">) => `${t.account}/${t.id}`;

/** Removes a thread; returns the new list and where it was, for undo. */
export function remove(list: Thread[], t: Thread): { list: Thread[]; index: number } {
  const index = list.findIndex((x) => key(x) === key(t));
  if (index < 0) return { list, index };
  return { list: [...list.slice(0, index), ...list.slice(index + 1)], index };
}

/** Puts a thread back where it was, unless it is already there. */
export function restore(list: Thread[], t: Thread, index: number): Thread[] {
  if (list.some((x) => key(x) === key(t))) return list;
  const i = Math.max(0, Math.min(index, list.length));
  return [...list.slice(0, i), t, ...list.slice(i)];
}

/** After removing the selected row, the next one takes its place (or the last). */
export function selectAfterRemove(list: Thread[], removedIndex: number): string | null {
  if (list.length === 0) return null;
  return key(list[Math.min(removedIndex, list.length - 1)]);
}

/** Filters the unified list to one account, or keeps all. */
export function visible(list: Thread[], account: string | null): Thread[] {
  return account ? list.filter((t) => t.account === account) : list;
}
