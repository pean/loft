import { useState } from "react";
import type { Account } from "../api";
import { grouped } from "../format";
import { Icon } from "./Icon";

/** null = All inboxes; otherwise one account's email. */
export type Mailbox = string | null;

export function Sidebar({ accounts, colors, counts, total, mailbox, onSelect, onSignIn, signingIn }: {
  accounts: Account[];
  colors: Map<string, string>;
  counts: Map<string, number>;
  total: number;
  mailbox: Mailbox;
  onSelect: (m: Mailbox) => void;
  onSignIn: (email: string) => void;
  signingIn: string | null;
}) {
  // Folded sections, by "g:<group>" and "a:<email>". Everything starts open.
  const [folded, setFolded] = useState<Set<string>>(new Set());
  const toggle = (k: string) =>
    setFolded((f) => {
      const n = new Set(f);
      if (n.has(k)) n.delete(k);
      else n.add(k);
      return n;
    });

  return (
    <nav className="sidebar" aria-label="Mailboxes">
      <button className={`side-item${mailbox === null ? " active" : ""}`} onClick={() => onSelect(null)}
        data-tip="Every account's inbox in one list">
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
                          <button className={`side-item${mailbox === a.email ? " active" : ""}`} onClick={() => onSelect(a.email)}
                            data-tip={`Only ${a.name}'s inbox`}>
                            <Icon name="inbox" size={13} color="var(--blue)" />
                            <span style={{ flex: 1 }}>Inbox</span>
                          </button>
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
