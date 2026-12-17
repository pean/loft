// The keys this slice handles. The full keymap is in the "loft keyboard
// shortcuts" doc; keys land here as their features do.
import { tinykeys } from "tinykeys";

export interface Actions {
  next: () => void;
  prev: () => void;
  first: () => void;
  last: () => void;
  archive: () => void;
  undo: () => void;
  reloadConfig: () => void;
}

export function bindKeys(target: Window, a: Actions): () => void {
  const run = (f: () => void) => (e: KeyboardEvent) => {
    e.preventDefault();
    f();
  };
  return tinykeys(target, {
    j: run(a.next),
    k: run(a.prev),
    "g g": run(a.first),
    "Shift+g": run(a.last),
    a: run(a.archive),
    "Shift+u": run(a.undo),
    "$mod+r": run(a.reloadConfig),
  });
}
