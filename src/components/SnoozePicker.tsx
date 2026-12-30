// "Snooze until": a short list of times (z). Enter or a click picks, Esc closes;
// "Pick a date…" asks for a day. Nothing else in loft reacts while it is open.
import { useEffect, useRef, useState } from "react";
import { choices, describe, onDate, stamp, type Choice, type When } from "../snooze";

export function SnoozePicker({ title, onPick, onClose }: {
  title: string;
  /** `when` says which choice, for `.` to repeat it; `at` is where it comes back. */
  onPick: (when: When, at: Date) => void;
  onClose: () => void;
}) {
  const [now] = useState(() => new Date());
  const items = choices(now);
  const [index, setIndex] = useState(0);
  const [asking, setAsking] = useState(false);
  const [day, setDay] = useState("");
  const box = useRef<HTMLDivElement | null>(null);
  const input = useRef<HTMLInputElement | null>(null);
  useEffect(() => (asking ? input.current : box.current)?.focus(), [asking]);

  const pick = (c: Choice) => (c.at ? onPick(c.id, c.at) : setAsking(true));
  const at = onDate(day);

  const onKeyDown = (e: React.KeyboardEvent) => {
    const down = e.key === "ArrowDown" || e.key === "j" || (e.ctrlKey && e.key === "n");
    const up = e.key === "ArrowUp" || e.key === "k" || (e.ctrlKey && e.key === "p");
    if (e.key === "Escape") {
      e.preventDefault();
      if (asking) setAsking(false);
      else onClose();
    } else if (asking) {
      if (e.key === "Enter") {
        e.preventDefault();
        if (at) onPick("date", at);
      }
    } else if (down || up) {
      e.preventDefault();
      setIndex((i) => (i + (down ? 1 : items.length - 1)) % items.length);
    } else if (e.key === "Enter") {
      e.preventDefault();
      pick(items[index]);
    }
    e.stopPropagation();
  };

  return (
    <div className="overlay" onMouseDown={onClose}>
      <div className="picker snooze" role="dialog" aria-label={title} ref={box} tabIndex={-1} onKeyDown={onKeyDown}
        onMouseDown={(e) => e.stopPropagation()}>
        <p className="picker-title">{title}</p>
        {asking ? (
          <div className="snooze-date">
            <input ref={input} type="date" value={day} min={stamp(now).slice(0, 10)} onChange={(e) => setDay(e.target.value)}
              aria-label="Day" />
            <span className="muted">{at ? describe(stamp(at), now) : "Pick a day"} · Enter</span>
          </div>
        ) : (
          <div role="listbox" aria-label="Snooze until">
            {items.map((c, i) => (
              <button key={c.id} role="option" aria-selected={i === index} className={i === index ? "on" : ""}
                onMouseEnter={() => setIndex(i)} onClick={() => pick(c)}>
                <span>{c.name}</span>
                {c.at && <span className="muted">{describe(stamp(c.at), now)}</span>}
              </button>
            ))}
          </div>
        )}
      </div>
    </div>
  );
}
