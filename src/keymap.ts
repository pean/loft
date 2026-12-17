// The keys loft handles so far. The full keymap is in the "loft keyboard
// shortcuts" doc; keys land here as their features do.
import { tinykeys } from "tinykeys";

export interface Actions {
  next: () => void;
  prev: () => void;
  first: () => void;
  last: () => void;
  open: () => void;
  back: () => void;
  toggleMessage: () => void;
  scrollDown: () => void;
  scrollUp: () => void;
  images: () => void;
  openInGmail: () => void;
  openAttachments: () => void;
  downloadAll: () => void;
  archive: () => void;
  undo: () => void;
  reloadConfig: () => void;
}

export function bindKeys(target: Window, a: Actions): () => void {
  const run = (f: () => void) => (e: KeyboardEvent) => {
    // leave typing in text fields alone
    const t = e.target as HTMLElement | null;
    if (t && (t.isContentEditable || ["INPUT", "TEXTAREA", "SELECT"].includes(t.tagName))) return;
    e.preventDefault();
    f();
  };
  return tinykeys(target, {
    j: run(a.next),
    k: run(a.prev),
    "g g": run(a.first),
    "Shift+g": run(a.last),
    Enter: run(a.open),
    l: run(a.open),
    Escape: run(a.back),
    h: run(a.back),
    o: run(a.toggleMessage),
    "Control+e": run(a.scrollDown),
    "Control+y": run(a.scrollUp),
    i: run(a.images),
    "Shift+b": run(a.openInGmail),
    "Shift+o": run(a.openAttachments),
    "Shift+d": run(a.downloadAll),
    a: run(a.archive),
    "Shift+u": run(a.undo),
    "$mod+r": run(a.reloadConfig),
  });
}
