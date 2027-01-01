import { useEffect, useRef } from "react";
import type { Account, Thread } from "../api";
import { listDate } from "../format";
import { describe } from "../snooze";
import { key } from "../inbox";
import { Icon } from "./Icon";

export function ThreadList({ active, title, threads, selected, marked, empty, onSelect, accounts, colors, loading, refreshing, onRefresh, children }: {
  /** The keys drive the list. */
  active: boolean;
  title: string;
  threads: Thread[];
  selected: string | null;
  /** Rows marked with x. */
  marked: Set<string>;
  /** What an empty list says. */
  empty: string;
  onSelect: (k: string) => void;
  accounts: Map<string, Account>;
  colors: Map<string, string>;
  loading: boolean;
  /** Gmail is being asked right now. */
  refreshing: boolean;
  onRefresh: () => void;
  /** The status lines, drawn over the bottom of the list. */
  children?: React.ReactNode;
}) {
  const selectedRef = useRef<HTMLButtonElement | null>(null);
  useEffect(() => {
    selectedRef.current?.scrollIntoView?.({ block: "nearest" });
  }, [selected]);

  return (
    <section className={`list${active ? " is-active" : ""}`} aria-label="Conversations">
      <div className="list-head">
        <h1>{title}</h1>
        <span>{loading && threads.length === 0 ? "" : `${threads.length} conversations`}</span>
        <button className={`iconbtn refresh${refreshing ? " spinning" : ""}`} aria-label="Refresh"
          data-tip={refreshing ? "Checking Gmail…" : "Refresh (R)"} onClick={onRefresh}>
          <Icon name="refresh" size={14} color="var(--sky)" />
        </button>
      </div>
      {threads.length === 0 ? (
        <div className="empty">{loading ? "Loading…" : empty}</div>
      ) : (
        <div className="rows" role="listbox" aria-label={title}>
          {threads.map((t) => {
            const k = key(t);
            const acc = accounts.get(t.account);
            const isSel = k === selected;
            return (
              <button key={k} ref={isSel ? selectedRef : undefined} role="option" aria-selected={isSel}
                className={`row${isSel ? " selected" : ""}${t.unread ? " unread" : ""}${marked.has(k) ? " marked" : ""}`} onClick={() => onSelect(k)}>
                <span className="dot">{marked.has(k) ? <i className="mark" aria-label="Marked" /> : t.unread && <i aria-label="Unread" />}</span>
                <span className="main">
                  <span className="line">
                    <span className="from">{t.from}</span>
                    {acc && <span className="chip" style={{ color: colors.get(acc.group) }}>{acc.name}</span>}
                    {t.snoozed
                      ? <span className="date snoozed" data-tip="When it comes back">{describe(t.snoozed.until)}</span>
                      : <span className="date">{listDate(t.date)}</span>}
                  </span>
                  <span className="line">
                    {t.draft && <span className="draft">Draft</span>}
                    <span className="subject">{t.subject}</span>
                    {t.count > 1 && <span className="muted">({t.count})</span>}
                  </span>
                  <span className="snippet">{t.snippet}</span>
                </span>
                {t.starred && <Icon name="star" size={13} color="var(--yellow)" fill="var(--yellow)" />}
              </button>
            );
          })}
        </div>
      )}
      {children}
    </section>
  );
}
