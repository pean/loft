import { useImperativeHandle, useState, type Ref } from "react";
import { api, type Account, type Label } from "../api";
import { grouped } from "../format";
import { ARCHIVE, SNOOZED } from "../inbox";
import { Icon } from "./Icon";

/** Gmail's own mailboxes, per account, under its inbox. */
const SPECIAL = [
  { id: "STARRED", name: "Starred", icon: "star", color: "var(--yellow)" },
  { id: SNOOZED, name: "Snoozed", icon: "clock", color: "var(--sky)" },
  { id: "DRAFT", name: "Drafts", icon: "pen", color: "var(--peach)" },
  { id: "SENT", name: "Sent", icon: "send", color: "var(--green)" },
  { id: ARCHIVE, name: "Archive", icon: "archive", color: "var(--teal)" },
  { id: "TRASH", name: "Trash", icon: "trash", color: "var(--red)" },
] as const;

/**
 * null = All inboxes; otherwise one account's inbox, or one of its labels.
 * Without an account: that label in all of them, or in one group's accounts
 * (`group`; no label is the group's inbox).
 */
export type Mailbox =
  | { account: string; label?: Label }
  | { account: null; label: Label; group?: undefined }
  | { account: null; group: string; label?: Label }
  | null;

export const ALL_STARRED: Mailbox = { account: null, label: { id: "STARRED", name: "All starred" } };
export const groupInbox = (group: string): Mailbox => ({ account: null, group });
export const groupStarred = (group: string): Mailbox => ({ account: null, group, label: { id: "STARRED", name: `${group} starred` } });
/** The mailbox lists starred conversations from several accounts. */
export const isStarredBox = (m: Mailbox) => m !== null && m.account === null && m.label?.id === "STARRED";
export const ALL_SNOOZED: Mailbox = { account: null, label: { id: SNOOZED, name: "All snoozed" } };
export const groupSnoozed = (group: string): Mailbox => ({ account: null, group, label: { id: SNOOZED, name: `${group} snoozed` } });
/** Any snoozed mailbox: all of them, a group's or one account's. Gmail has no label for them, so they list differently. */
export const isSnoozedBox = (m: Mailbox) => m !== null && m.label?.id === SNOOZED;
/** A group's mailboxes need two accounts to be worth a line of their own. */
const hasGroupBoxes = (as: Account[]) => as.filter((a) => a.signedIn).length > 1;

/** One line of the sidebar as the keys see it, in screen order. */
interface Row {
  id: string;
  /** Opens a mailbox; or folds or unfolds the section `fold`; or signs in `signIn`. */
  mailbox?: Mailbox;
  fold?: string;
  signIn?: string;
}

/** What the keys do in the sidebar while it's the active pane. */
export interface SidebarKeys {
  move: (d: number) => void;
  jump: (i: number) => void;
  /** Opens the mailbox under the cursor (or folds the section, or signs in); true when it chose a mailbox. */
  open: () => boolean;
  /** Puts the cursor on the open mailbox. */
  reset: () => void;
}

const mailboxId = (m: Mailbox) => (m === null ? "all" : `m:${m.account ?? (m.group !== undefined ? `@${m.group}` : "")}:${m.label?.id ?? "INBOX"}`);

export function Sidebar({ accounts, colors, counts, total, labels, mailbox, onSelect, onSignIn, signingIn, initialFolded, active, keys }: {
  accounts: Account[];
  /** Folded sections saved last time. */
  initialFolded: string[];
  colors: Map<string, string>;
  counts: Map<string, number>;
  total: number;
  labels: Map<string, Label[]>;
  mailbox: Mailbox;
  onSelect: (m: Mailbox) => void;
  onSignIn: (email: string) => void;
  signingIn: string | null;
  /** The keys drive the sidebar: show the cursor. */
  active: boolean;
  keys: Ref<SidebarKeys>;
}) {
  // Folded sections, by "g:<group>", "a:<email>" and "l:<email>". Kept across launches.
  const [folded, setFolded] = useState<Set<string>>(() => new Set(initialFolded));
  const toggle = (k: string) =>
    setFolded((f) => {
      const n = new Set(f);
      if (!n.delete(k)) n.add(k);
      api.setFolded([...n]).catch(() => {}); // only costs the folds next launch
      return n;
    });

  // Every row in screen order, folded sections left out, like the render below.
  const rows: Row[] = [
    { id: "all", mailbox: null },
    { id: mailboxId(ALL_STARRED), mailbox: ALL_STARRED },
    { id: mailboxId(ALL_SNOOZED), mailbox: ALL_SNOOZED },
  ];
  for (const { group, accounts: as } of grouped(accounts)) {
    const g = `g:${group}`;
    rows.push({ id: g, fold: g });
    if (folded.has(g)) continue;
    if (hasGroupBoxes(as)) {
      for (const m of [groupInbox(group), groupStarred(group), groupSnoozed(group)]) rows.push({ id: mailboxId(m), mailbox: m });
    }
    for (const a of as) {
      const ak = `a:${a.email}`;
      rows.push({ id: ak, fold: ak });
      if (folded.has(ak)) continue;
      if (!a.signedIn) {
        rows.push({ id: `s:${a.email}`, signIn: a.email });
        continue;
      }
      for (const m of [{ account: a.email }, ...SPECIAL.map((l) => ({ account: a.email, label: l as Label }))]) {
        rows.push({ id: mailboxId(m), mailbox: m });
      }
      const ls = labels.get(a.email) ?? [];
      if (ls.length === 0) continue;
      const lk = `l:${a.email}`;
      rows.push({ id: lk, fold: lk });
      if (folded.has(lk)) continue;
      for (const l of ls) {
        const m = { account: a.email, label: l };
        rows.push({ id: mailboxId(m), mailbox: m });
      }
    }
  }

  const [cursorId, setCursorId] = useState(() => mailboxId(mailbox));
  // a row that folded away leaves the cursor on the section that hid it
  let at = rows.findIndex((r) => r.id === cursorId);
  if (at < 0) at = Math.max(0, rows.findIndex((r) => r.id === mailboxId(mailbox)));
  const row = rows[at];
  const cursorAt = (i: number) => setCursorId(rows[Math.max(0, Math.min(rows.length - 1, i))].id);

  useImperativeHandle(keys, () => ({
    move: (d) => cursorAt(at + d),
    jump: (i) => cursorAt(i < 0 ? rows.length - 1 : i),
    open: () => {
      if (row.signIn) onSignIn(row.signIn);
      if (row.fold) toggle(row.fold);
      if (row.fold || row.signIn) return false;
      onSelect(row.mailbox ?? null);
      return true;
    },
    reset: () => setCursorId(mailboxId(mailbox)),
  }));
  const cur = (id: string) => (active && row?.id === id ? " cursor" : "");

  return (
    <nav className={`sidebar${active ? " is-active" : ""}`} aria-label="Mailboxes">
      <button className={`side-item${mailbox === null ? " active" : ""}${cur("all")}`} onClick={() => onSelect(null)}
        data-tip="Every account's inbox in one list (gi)">
        <Icon name="inbox" size={15} />
        <span style={{ flex: 1 }}>All inboxes</span>
        <span className="count">{total}</span>
      </button>
      <button className={`side-item${mailboxId(mailbox) === mailboxId(ALL_STARRED) ? " active" : ""}${cur(mailboxId(ALL_STARRED))}`}
        onClick={() => onSelect(ALL_STARRED)} data-tip="Every account's starred conversations in one list (gs)">
        <Icon name="star" size={15} color="var(--yellow)" />
        <span style={{ flex: 1 }}>All starred</span>
      </button>

      {grouped(accounts).map(({ group, accounts: members }) => {
        const open = !folded.has(`g:${group}`);
        const color = colors.get(group);
        return (
          <div key={group}>
            <button className={`side-item group-head${cur(`g:${group}`)}`} style={{ color }} aria-expanded={open} onClick={() => toggle(`g:${group}`)}
              data-tip={`${open ? "Fold" : "Unfold"} ${group}`}>
              <Icon name="chevron" size={12} className={`chev${open ? " open" : ""}`} />
              {group}
            </button>
            {open && hasGroupBoxes(members) && (
              <div className="account-body">
                <button className={`side-item${mailboxId(mailbox) === mailboxId(groupInbox(group)) ? " active" : ""}${cur(mailboxId(groupInbox(group)))}`}
                  onClick={() => onSelect(groupInbox(group))} data-tip={`Every ${group} account's inbox in one list (gI)`}>
                  <Icon name="inbox" size={13} color="var(--blue)" />
                  <span style={{ flex: 1 }}>Inbox</span>
                </button>
                <button className={`side-item${mailboxId(mailbox) === mailboxId(groupStarred(group)) ? " active" : ""}${cur(mailboxId(groupStarred(group)))}`}
                  onClick={() => onSelect(groupStarred(group))} data-tip={`Every ${group} account's starred conversations in one list (gS)`}>
                  <Icon name="star" size={13} color="var(--yellow)" />
                  <span style={{ flex: 1 }}>Starred</span>
                </button>
                <button className={`side-item${mailboxId(mailbox) === mailboxId(groupSnoozed(group)) ? " active" : ""}${cur(mailboxId(groupSnoozed(group)))}`}
                  onClick={() => onSelect(groupSnoozed(group))} data-tip={`Everything snoozed in ${group}'s accounts (gZ)`}>
                  <Icon name="clock" size={13} color="var(--sky)" />
                  <span style={{ flex: 1 }}>Snoozed</span>
                </button>
              </div>
            )}
            {open &&
              members.map((a) => {
                const aOpen = !folded.has(`a:${a.email}`);
                return (
                  <div key={a.email}>
                    <button className={`side-item account-head${cur(`a:${a.email}`)}`} aria-expanded={aOpen} onClick={() => toggle(`a:${a.email}`)}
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
                            <button className={`side-item${mailbox?.account === a.email && !mailbox.label ? " active" : ""}${cur(mailboxId({ account: a.email }))}`}
                              onClick={() => onSelect({ account: a.email })}
                              data-tip={`Only ${a.name}'s inbox${accounts.indexOf(a) < 4 ? ` (g${accounts.indexOf(a) + 1})` : ""}`}>
                              <Icon name="inbox" size={13} color="var(--blue)" />
                              <span style={{ flex: 1 }}>Inbox</span>
                            </button>
                            {SPECIAL.map((l) => (
                              <button key={l.id}
                                className={`side-item${mailbox?.account === a.email && mailbox.label?.id === l.id ? " active" : ""}${cur(mailboxId({ account: a.email, label: l as Label }))}`}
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
                                  <button className={`side-item labels-head${cur(`l:${a.email}`)}`} aria-expanded={lOpen} onClick={() => toggle(`l:${a.email}`)}
                                    data-tip={`${lOpen ? "Fold" : "Unfold"} ${a.name}'s labels`}>
                                    <Icon name="chevron" size={11} className={`chev${lOpen ? " open" : ""}`} />
                                    Labels
                                  </button>
                                  {lOpen && labels.get(a.email)!.map((l) => (
                                    <button key={l.id}
                                      className={`side-item label${mailbox?.account === a.email && mailbox.label?.id === l.id ? " active" : ""}${cur(mailboxId({ account: a.email, label: l }))}`}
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
                          <button className={`side-item sign-in${cur(`s:${a.email}`)}`} disabled={signingIn !== null} onClick={() => onSignIn(a.email)}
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
