// A small filter-as-you-type list, for "move to label" (m) and "go to
// label" (gl). Enter picks, Esc closes; nothing else in loft reacts while
// it is open.
import { useEffect, useMemo, useRef, useState } from "react";

export interface PickerItem {
  id: string;
  name: string;
}

export type Pick<T> = { item: T } | { create: string };

export function Picker<T extends PickerItem>({ title, items, allowCreate, onPick, onClose }: {
  title: string;
  items: T[];
  /** Offer "Create label …" when the text matches nothing exactly. */
  allowCreate?: boolean;
  onPick: (p: Pick<T>) => void;
  onClose: () => void;
}) {
  const [text, setText] = useState("");
  const [index, setIndex] = useState(0);
  const input = useRef<HTMLInputElement | null>(null);
  useEffect(() => input.current?.focus(), []);

  const q = text.trim().toLowerCase();
  const shown = useMemo(() => items.filter((i) => i.name.toLowerCase().includes(q)), [items, q]);
  const canCreate = allowCreate && q !== "" && !items.some((i) => i.name.toLowerCase() === q);
  const count = shown.length + (canCreate ? 1 : 0);
  useEffect(() => setIndex(0), [q]);

  const pick = (i: number) => {
    if (i < shown.length) onPick({ item: shown[i] });
    else if (canCreate) onPick({ create: text.trim() });
  };

  const onKeyDown = (e: React.KeyboardEvent) => {
    const down = e.key === "ArrowDown" || (e.ctrlKey && e.key === "n");
    const up = e.key === "ArrowUp" || (e.ctrlKey && e.key === "p");
    if (down || up) {
      e.preventDefault();
      if (count) setIndex((i) => (i + (down ? 1 : count - 1)) % count);
    } else if (e.key === "Enter") {
      e.preventDefault();
      pick(index);
    } else if (e.key === "Escape") {
      e.preventDefault();
      onClose();
    }
    e.stopPropagation();
  };

  return (
    <div className="overlay" onMouseDown={onClose}>
      <div className="picker" role="dialog" aria-label={title} onMouseDown={(e) => e.stopPropagation()}>
        <input ref={input} value={text} onChange={(e) => setText(e.target.value)} onKeyDown={onKeyDown}
          placeholder={title} aria-label={title} spellCheck={false} />
        <div role="listbox" aria-label="Labels">
          {shown.slice(0, 50).map((it, i) => (
            <button key={it.id} role="option" aria-selected={i === index} className={i === index ? "on" : ""}
              onMouseEnter={() => setIndex(i)} onClick={() => pick(i)}>
              {it.name}
            </button>
          ))}
          {canCreate && (
            <button role="option" aria-selected={index === shown.length} className={index === shown.length ? "on" : ""}
              onMouseEnter={() => setIndex(shown.length)} onClick={() => pick(shown.length)}>
              Create label “{text.trim()}”
            </button>
          )}
          {count === 0 && <p className="muted">No labels match.</p>}
        </div>
      </div>
    </div>
  );
}
