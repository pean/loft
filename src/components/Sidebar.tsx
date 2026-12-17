import { useState } from "react";

/** Gmail's own mailboxes, per account, under its inbox. */
const SPECIAL = [
  { id: "DRAFT", name: "Drafts", icon: "pen", color: "var(--peach)" },
  { id: "SENT", name: "Sent", icon: "send", color: "var(--green)" },
] as const;

const FOLDED_KEY = "loft.sidebar.folded";

function loadFolded(): Set<string> {
  try {
    const v: unknown = JSON.parse(localStorage.getItem(FOLDED_KEY) ?? "[]");
    return new Set(Array.isArray(v) ? v.filter((x): x is string => typeof x === "string") : []);
  } catch {
    return new Set();
  }
}

function saveFolded(f: Set<string>) {
  try {
    localStorage.setItem(FOLDED_KEY, JSON.stringify([...f]));
  } catch {
    // only costs the fold state next launch
  }
}
import type { Account, Label } from "../api";
import { grouped } from "../format";
import { Icon } from "./Icon";

/** null = All inboxes; otherwise one account's inbox, or one of its labels. */
export type Mailbox = { account: string; label?: Label } | null;

export function Sidebar({ accounts, colors, counts, total, labels, mailbox, onSelect, onSignIn, signingIn }: {
  accounts: Account[];
  colors: Map<string, string>;
  counts: Map<string, number>;
  total: number;
  labels: Map<string, Label[]>;
  mailbox: Mailbox;
  onSelect: (m: Mailbox) => void;
  onSignIn: (email: string) => void;
  signingIn: string | null;
}) {
  // Folded sections, by "g:<group>", "a:<email>" and "l:<email>". Kept across launches.
  const [folded, setFolded] = useState<Set<string>>(loadFolded);
  const toggle = (k: string) =>
    setFolded((f) => {
      const n = new Set(f);
      if (n.has(k)) n.delete(k);
      else n.add(k);
      saveFolded(n);
      return n;
    });

  return (
    <nav className="sidebar" aria-label="Mailboxes">
      <button className={`side-item${mailbox === null ? " active" : ""}`} onClick={() => onSelect(null)}
        data-tip="Every account's inbox in one list (gi)">
        <Icon name="inbox" size={15} />
        <span style={{ flex: 1 }}>All inboxes</span>
        <span className="count">{total}</span>
      </button>

      {grouped(accounts).map(({ group, accounts }) => {
        const open = !folded.has(`g:${group}`);
        const color = colors.get(group);
        return (
          <div key={group}>
            <button className="side-item group-head" style={{ color }} aria-expanded={open} onClick={() => toggle(`g:${group}`)}
              data-tip={`${open ? "Fold" : "Unfold"} ${group}`}>
              <Icon name="chevron" size={12} className={`chev${open ? " open" : ""}`} />
              {group}
            </button>
            {open &&
              accounts.map((a) => {
                const aOpen = !folded.has(`a:${a.email}`);
                return (
                  <div key={a.email}>
                    <button className="side-item account-head" aria-expanded={aOpen} onClick={() => toggle(`a:${a.email}`)}
                      data-tip={`${a.email}: ${aOpen ? "fold" : "unfold"}`}>
                      <Icon name="chevron" size={12} className={`chev${aOpen ? " open" : ""}`} />
                      <span className="badge" style={{ background: color }}>{a.name[0]?.toUpperCase()}</span>
                      <span style={{ flex: 1 }}>{a.name}</span>
                      {a.signedIn && <span className="count">{counts.get(a.email) ?? 0}</span>}
                    </button>
                    {aOpen && (
                      <div className="account-body">
                        {a.signedIn ? (
                          <>
                            <button className={`side-item${mailbox?.account === a.email && !mailbox.label ? " active" : ""}`}
                              onClick={() => onSelect({ account: a.email })}
                              data-tip={`Only ${a.name}'s inbox (g${accounts.indexOf(a) + 1})`}>
                              <Icon name="inbox" size={13} color="var(--blue)" />
                              <span style={{ flex: 1 }}>Inbox</span>
                            </button>
                            {SPECIAL.map((l) => (
                              <button key={l.id}
                                className={`side-item${mailbox?.account === a.email && mailbox.label?.id === l.id ? " active" : ""}`}
                                onClick={() => onSelect({ account: a.email, label: l })}
                                data-tip={`${l.name} in ${a.name}`}>
                                <Icon name={l.icon} size={13} color={l.color} />
                                <span style={{ flex: 1 }}>{l.name}</span>
                              </button>
                            ))}
                            {(labels.get(a.email)?.length ?? 0) > 0 && (() => {
                              const lOpen = !folded.has(`l:${a.email}`);
                              return (
                                <>
                                  <button className="side-item labels-head" aria-expanded={lOpen} onClick={() => toggle(`l:${a.email}`)}
                                    data-tip={`${lOpen ? "Fold" : "Unfold"} ${a.name}'s labels`}>
                                    <Icon name="chevron" size={11} className={`chev${lOpen ? " open" : ""}`} />
                                    Labels
                                  </button>
                                  {lOpen && labels.get(a.email)!.map((l) => (
                                    <button key={l.id}
                                      className={`side-item label${mailbox?.account === a.email && mailbox.label?.id === l.id ? " active" : ""}`}
                                      onClick={() => onSelect({ account: a.email, label: l })}
                                      data-tip={`${l.name} in ${a.name}`}>
                                      <Icon name="tag" size={12} color="var(--mauve)" />
                                      <span style={{ flex: 1, minWidth: 0, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>{l.name}</span>
                                    </button>
                                  ))}
                                </>
                              );
                            })()}
                          </>
                        ) : (
                          <button className="side-item sign-in" disabled={signingIn !== null} onClick={() => onSignIn(a.email)}
                            data-tip={`Sign in as ${a.email} in your browser`}>
                            <Icon name="alert" size={13} />
                            {signingIn === a.email ? "Waiting for the browser…" : "Sign in"}
                          </button>
                        )}
                      </div>
                    )}
                  </div>
                );
              })}
          </div>
        );
      })}
    </nav>
  );
}
