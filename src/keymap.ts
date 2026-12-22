// The keys loft handles so far. The full keymap is in the "loft keyboard
// shortcuts" doc; keys land here as their features do.
import { tinykeys } from "tinykeys";
import { labelBinding } from "./inbox";

export interface Actions {
  next: () => void;
  prev: () => void;
  first: () => void;
  last: () => void;
  halfDown: () => void;
  halfUp: () => void;
  back: () => void;
  left: () => void;
  right: () => void;
  fold: (how: "toggle" | "open" | "close") => void;
  foldAll: (open: boolean) => void;
  allInboxes: () => void;
  allStarred: () => void;
  groupInbox: () => void;
  groupStarred: () => void;
  accountInbox: (n: number) => void;
  goToLabel: () => void;
  scrollDown: () => void;
  scrollUp: () => void;
  pageDown: () => void;
  pageUp: () => void;
  images: () => void;
  openInGmail: () => void;
  openAttachments: () => void;
  downloadAll: () => void;
  archive: () => void;
  trash: () => void;
  move: () => void;
  moveByKey: (k: string) => void;
  repeat: () => void;
  star: () => void;
  unread: () => void;
  mark: () => void;
  markSender: () => void;
  undo: () => void;
  compose: () => void;
  refresh: () => void;
  search: () => void;
  reply: () => void;
  forward: () => void;
  help: () => void;
  reloadConfig: () => void;
}

/** `labelKeys`: the keys after M from the config. `blocked`: an overlay is open. */
export function bindKeys(target: Window, a: Actions, labelKeys: string[], blocked: () => boolean): () => void {
  const run = (f: () => void, always = false) => (e: KeyboardEvent) => {
    // leave typing in text fields alone
    const t = e.target as HTMLElement | null;
    if (t && (t.isContentEditable || ["INPUT", "TEXTAREA", "SELECT"].includes(t.tagName))) return;
    if (blocked() && !always) return;
    e.preventDefault();
    f();
  };
  // tinykeys runs only the first binding that matches, so sequences (M r)
  // come before the single keys they end with (r).
  const bindings: Record<string, (e: KeyboardEvent) => void> = {};
  // vim folds, for messages and the sidebar; first, or M's sequences would swallow zM
  Object.assign(bindings, {
    "z a": run(() => a.fold("toggle")),
    "z o": run(() => a.fold("open")),
    "z c": run(() => a.fold("close")),
    "z Shift+r": run(() => a.foldAll(true)),
    "z Shift+m": run(() => a.foldAll(false)),
  });
  for (const k of labelKeys) bindings[labelBinding(k)] = run(() => a.moveByKey(k));
  Object.assign(bindings, {
    j: run(a.next),
    k: run(a.prev),
    "g g": run(a.first),
    "Shift+g": run(a.last),
    "Control+d": run(a.halfDown),
    "Control+u": run(a.halfUp),
    l: run(a.right),
    Enter: run(a.right),
    Escape: run(a.back, true),
    h: run(a.left),
    "g i": run(a.allInboxes),
    "g s": run(a.allStarred),
    "g Shift+i": run(a.groupInbox),
    "g Shift+s": run(a.groupStarred),
    "g 1": run(() => a.accountInbox(0)),
    "g 2": run(() => a.accountInbox(1)),
    "g 3": run(() => a.accountInbox(2)),
    "g 4": run(() => a.accountInbox(3)),
    "g l": run(a.goToLabel),
    "Control+e": run(a.scrollDown),
    "Control+y": run(a.scrollUp),
    Space: run(a.pageDown),
    "Control+f": run(a.pageDown),
    "Control+b": run(a.pageUp),
    i: run(a.images),
    "Shift+b": run(a.openInGmail),
    "Shift+o": run(a.openAttachments),
    "Shift+d": run(a.downloadAll),
    a: run(a.archive),
    d: run(a.trash),
    m: run(a.move),
    ".": run(a.repeat),
    s: run(a.star),
    u: run(a.unread),
    x: run(a.mark),
    // Shift is optional: * is Shift-8 here, Shift-' on Swedish keyboards
    "[Shift]+*": run(a.markSender),
    "Shift+u": run(a.undo),
    // Shift is optional: on Swedish and other keyboards / is Shift-7
    "[Shift]+/": run(a.search),
    "Shift+r": run(a.refresh),
    c: run(a.compose),
    r: run(a.reply),
    f: run(a.forward),
    "Shift+?": run(a.help, true),
    "$mod+r": run(a.reloadConfig),
  });
  return tinykeys(target, bindings);
}
