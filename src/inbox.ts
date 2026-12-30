// Pure list operations behind optimistic triage and undo.
import type { Label, Thread } from "./api";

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

/** Keeps the conversations of a group's accounts; all of them without a scope. */
export function inScope(list: Thread[], scope: Set<string> | null): Thread[] {
  return scope ? list.filter((t) => scope.has(t.account)) : list;
}

/** A change to conversations, as the server and the lists see it. */
export type Op =
  | { kind: "labels"; add: string[]; remove: string[] }
  | { kind: "trash"; back: boolean };

export function inverse(op: Op): Op {
  return op.kind === "trash" ? { kind: "trash", back: !op.back } : { kind: "labels", add: op.remove, remove: op.add };
}

/** loft's name for archived mail, which has no label in Gmail. */
export const ARCHIVE = "ARCHIVE";

/** In an op's `remove`: the snooze label the conversation has, whichever it is. */
export const SNOOZED = "SNOOZED";

/** Whether the op takes the conversation `t` out of a list showing `label`. */
export function removesFrom(op: Op, label: string, t?: Thread): boolean {
  if (op.kind === "trash") return label === "TRASH" ? op.back : !op.back;
  if (label === SNOOZED) return !!t?.snoozed && op.remove.includes(t.snoozed.label);
  if (label === ARCHIVE) return op.add.includes("INBOX");
  return op.remove.includes(label);
}

/** Moving to a label from a list showing `view` ("" for a search): out of your own label or the trash, otherwise out of the inbox. */
export function moveOp(to: string, view: string): Op {
  if (view === SNOOZED) return { kind: "labels", add: [to], remove: [SNOOZED] };
  const from = ["", "STARRED", "DRAFT", "SENT", ARCHIVE].includes(view) ? "INBOX" : view;
  return { kind: "labels", add: [to], remove: from === to ? [] : [from] };
}

/** The row's flags after the op. */
export function applyFlags(t: Thread, op: Op): Thread {
  if (op.kind !== "labels") return t;
  const flag = (name: string, now: boolean) => (op.add.includes(name) ? true : op.remove.includes(name) ? false : now);
  return { ...t, starred: flag("STARRED", t.starred), unread: flag("UNREAD", t.unread), inbox: flag("INBOX", t.inbox) };
}

/** The op as it applies to one conversation: leaving the inbox means nothing for one that isn't in it, and undoing it must not put it there. */
export function forThread(op: Op, t: Thread): Op {
  if (op.kind !== "labels") return op;
  // SNOOZED stands for the snooze label this conversation has, if any
  const own = t.snoozed?.label;
  const drop = (l: string) => (l === "INBOX" && !t.inbox) || (l === SNOOZED && !own);
  if (!op.remove.some((l) => drop(l) || l === SNOOZED)) return op;
  return { ...op, remove: op.remove.filter((l) => !drop(l)).map((l) => (l === SNOOZED ? own! : l)) };
}

/** The targets in groups that the same op applies to. */
export function groupByOp(targets: Thread[], op: Op): { targets: Thread[]; op: Op }[] {
  const groups = new Map<string, { targets: Thread[]; op: Op }>();
  for (const t of targets) {
    const o = forThread(op, t);
    const g = groups.get(JSON.stringify(o));
    if (g) g.targets.push(t);
    else groups.set(JSON.stringify(o), { targets: [t], op: o });
  }
  return [...groups.values()];
}

/** Gmail's own label for the inbox; an account's label list only holds your own. */
export const INBOX_LABEL: Label = { id: "INBOX", name: "Inbox" };

/** Where mail can move, by name, ignoring case: one of the account's labels, or the inbox. */
export function findLabel(labels: Label[], name: string): Label | undefined {
  const n = name.trim().toLowerCase();
  return [INBOX_LABEL, ...labels].find((l) => l.name.toLowerCase() === n);
}

/** The tinykeys binding for a label key from the config: "v" → "Shift+m v". */
export function labelBinding(k: string): string {
  if (/^[A-Z]$/.test(k)) return `Shift+m Shift+${k.toLowerCase()}`;
  return `Shift+m ${k}`;
}
