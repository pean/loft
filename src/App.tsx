import { cleanUrl } from "./mail";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useMutation, useQueries, useQuery, useQueryClient, type QueryKey } from "@tanstack/react-query";
import { api, type Account, type AppView, type Attachment, type Conversation, type Inbox, type Label, type Thread } from "./api";
import { applyLocal, revertLocal, sameKey, type Part, type Undo } from "./cache";
import { useStatus } from "./useStatus";
import { useComposer } from "./useComposer";
import { SCROLL_STEP, useConversation } from "./useConversation";
import { groupColors } from "./format";
import { ARCHIVE, findLabel, groupByOp, INBOX_LABEL, inverse, key, moveOp, inScope, selectAfterRemove, SNOOZED, visible, type Op } from "./inbox";
import { choices, describe as untilText, stamp, type When } from "./snooze";
import { bindKeys } from "./keymap";
import { ALL_SNOOZED, ALL_STARRED, groupInbox, groupSnoozed, groupStarred, isSnoozedBox, isStarredBox, Sidebar, type Mailbox, type SidebarKeys } from "./components/Sidebar";
import { ThreadList } from "./components/ThreadList";
import { Status, type ErrorLine } from "./components/Status";
import { Reader } from "./components/Reader";
import { Tooltip } from "./components/Tooltip";
import { Picker, type Pick as PickResult } from "./components/Picker";
import { CheatSheet } from "./components/CheatSheet";
import { SnoozePicker } from "./components/SnoozePicker";
import { Composer } from "./components/Composer";
import { TitleBar } from "./components/TitleBar";
import { Toolbar } from "./components/Toolbar";
import bird from "./assets/bird.png";
import { forwardDraft, newDraft, replyDraft } from "./compose";

/** Like Gmail: a conversation on screen this long counts as read. */
const READ_AFTER_MS = 3000;

/** A triage action as meant, so `.` repeats the result, not a toggle. */
type Action =
  | { kind: "archive" }
  | { kind: "trash" }
  | { kind: "move"; label: string }
  | { kind: "star"; on: boolean }
  | { kind: "snooze"; when: When; /** For a picked date: where it comes back, `YYYY-MM-DDTHH:MM`. */ at?: string }
  | { kind: "unread"; on: boolean };

type PickerState =
  | { mode: "move"; account: string; targets: Thread[] }
  | { mode: "go"; account: string }
  | { mode: "snooze"; targets: Thread[] };

/** Rows moved by Ctrl-d / Ctrl-u. */
const HALF_PAGE = 8;

/** The first signed-in account of the group a mailbox shows, to write from. */
function groupAccount(mailbox: Mailbox, view: AppView | undefined): string | undefined {
  if (mailbox?.account !== null || mailbox.group === undefined) return undefined;
  return view?.accounts.find((a) => a.signedIn && a.group === mailbox.group)?.email;
}

export function App() {
  const qc = useQueryClient();
  const app = useQuery({ queryKey: ["app"], queryFn: api.appState });
  const folded = useQuery({ queryKey: ["folded"], queryFn: api.folded, staleTime: Infinity, retry: false });
  const view: AppView | undefined = app.data;
  const pollMs = (view?.pollSeconds ?? 60) * 1000;
  const anySignedIn = !!view?.accounts.some((a) => a.signedIn);
  // False until the first sync since launch answers: until then an empty
  // list means "not known yet", never inbox zero.
  const synced = useRef(false);
  const inbox = useQuery({
    queryKey: ["inbox"],
    queryFn: async () => {
      let fresh: Inbox;
      try {
        fresh = await api.inbox();
      } finally {
        synced.current = true;
      }
      // An account that failed keeps the rows it had, beside its red line.
      const failed = new Set(fresh.problems.map((p) => p.account));
      const kept = (qc.getQueryData<Inbox>(["inbox"])?.threads ?? []).filter((t) => failed.has(t.account));
      return kept.length ? { ...fresh, threads: [...fresh.threads, ...kept].sort((a, b) => b.date - a.date) } : fresh;
    },
    enabled: anySignedIn,
    // the next poll is the retry: an instant one only spends Gmail quota
    retry: false,
    refetchInterval: pollMs,
  });

  // At launch, show the inbox saved on disk while the first sync runs.
  useEffect(() => {
    if (!anySignedIn) return;
    api.inboxCached().then(
      (saved) => {
        if (!qc.getQueryData(["inbox"]) && saved.threads.length) qc.setQueryData(["inbox"], saved);
      },
      () => {},
    );
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [anySignedIn]);

  const [mailbox, setMailboxState] = useState<Mailbox>(null);
  const [marked, setMarked] = useState<Set<string>>(new Set());
  const [picker, setPicker] = useState<PickerState | null>(null);
  const [help, setHelp] = useState(false);
  // A Gmail search, in the mailbox's account or in all of them.
  const [search, setSearch] = useState<{ query: string; account: string | null } | null>(null);
  const [searchText, setSearchText] = useState("");
  const searchRef = useRef<HTMLInputElement | null>(null);
  const setMailbox = (m: Mailbox) => {
    setMailboxState(m);
    setSearch(null);
    setSearchText("");
    setMarked(new Set());
    setReading(false);
  };
  const [selected, setSelected] = useState<string | null>(null);
  const status = useStatus();
  const { note, notify, failures, fail, clearFailure } = status;
  const [signingIn, setSigningIn] = useState<string | null>(null);
  const undoStack = useRef<Undo[]>([]);
  /** The last triage action, for `.` to repeat on what's selected now. */
  const lastAction = useRef<Action | null>(null);
  // Which pane the keys drive: h and l move between them.
  const [pane, setPane] = useState<"sidebar" | "list" | "reader">("list");
  const sidebarKeys = useRef<SidebarKeys | null>(null);
  // Reader: whether keys drive the conversation, which messages are open,
  // and which one is selected.
  const reading = pane === "reader";
  const setReading = (r: boolean) => setPane(r ? "reader" : "list");

  const accounts = useMemo(() => new Map((view?.accounts ?? []).map((a) => [a.email, a] as [string, Account])), [view]);
  const colors = useMemo(() => groupColors((view?.accounts ?? []).map((a) => a.group)), [view]);
  const all = inbox.data?.threads ?? [];
  // Snoozed has no Gmail label to list: its own query, for all accounts, narrowed here.
  const snoozedBox = isSnoozedBox(mailbox);
  const labelView = useQuery({
    queryKey: ["label", mailbox?.account, mailbox?.label?.id],
    queryFn: () => api.labelThreads(mailbox!.account!, mailbox!.label!.id),
    enabled: !!mailbox?.account && !!mailbox.label && !snoozedBox,
    retry: false,
    refetchInterval: pollMs,
  });
  // All starred: the one mailbox besides the inbox that spans the accounts.
  const allStarred = isStarredBox(mailbox);
  // A group's mailboxes show only its accounts.
  const scope = useMemo(() => {
    const g = mailbox?.account === null ? mailbox.group : undefined;
    return g === undefined ? null : new Set((view?.accounts ?? []).filter((a) => a.group === g).map((a) => a.email));
  }, [mailbox, view]);
  const starredView = useQuery({
    queryKey: ["starred"],
    queryFn: api.starred,
    enabled: allStarred,
    retry: false,
    refetchInterval: pollMs,
  });
  const snoozedView = useQuery({
    queryKey: ["snoozed"],
    queryFn: api.snoozed,
    enabled: snoozedBox,
    retry: false,
    refetchInterval: pollMs,
  });
  const mailboxView = allStarred ? starredView : snoozedBox ? snoozedView : labelView;
  const searchKey: QueryKey = ["search", search?.account ?? "", search?.query ?? ""];
  const searchView = useQuery({
    queryKey: searchKey,
    queryFn: () => api.search(search!.query, search!.account),
    enabled: !!search,
    retry: false,
    staleTime: 60 * 1000,
  });
  const viewKey: QueryKey = search ? searchKey : allStarred ? ["starred"] : snoozedBox ? ["snoozed"] : mailbox?.label ? ["label", mailbox.account, mailbox.label.id] : ["inbox"];
  const threads = search
    ? (searchView.data?.threads ?? [])
    : allStarred ? inScope(starredView.data?.threads ?? [], scope)
    : snoozedBox ? visible(inScope(snoozedView.data?.threads ?? [], scope), mailbox?.account ?? null)
    : mailbox?.label ? (labelView.data ?? []) : inScope(visible(all, mailbox?.account ?? null), scope);

  // Each signed-in account's own labels, for the sidebar, m and M.
  const signedIn = (view?.accounts ?? []).filter((a) => a.signedIn);
  const labelQueries = useQueries({
    queries: signedIn.map((a) => ({
      queryKey: ["labels", a.email],
      queryFn: () => api.labels(a.email),
      staleTime: 10 * 60 * 1000,
      retry: false,
    })),
  });
  const labels = new Map(signedIn.map((a, i) => [a.email, labelQueries[i]?.data ?? []] as [string, Label[]]));
  const labelKeys = view?.labelKeys ?? {};
  const counts = useMemo(() => {
    const m = new Map<string, number>();
    for (const t of all) m.set(t.account, (m.get(t.account) ?? 0) + 1);
    return m;
  }, [all]);

  // Keep a valid selection: the first row when nothing (or something gone) is selected.
  useEffect(() => {
    if (threads.length === 0) {
      if (selected !== null) setSelected(null);
    } else if (!threads.some((t) => key(t) === selected)) {
      setSelected(key(threads[0]));
    }
  }, [threads, selected]);

  const current = threads.find((t) => key(t) === selected) ?? null;

  const reader = useConversation(current);
  const { shown, conversation, scrollRef } = reader;
  const conversationQuery = reader.query;
  const openMsgs = reader.open;
  const focusMsg = reader.focused;
  const setFocusMsg = reader.setFocused;

  const imagesQuery = useQuery({ queryKey: ["imagesAllowed"], queryFn: api.imagesAllowed, staleTime: Infinity });
  const imagesAllowed = useMemo(() => new Set(imagesQuery.data ?? []), [imagesQuery.data]);

  // ---- Triage: one engine for archive, delete, star, unread and labels ----

  const send = (targets: Thread[], op: Op) =>
    Promise.all(targets.map((t) => (op.kind === "trash" ? api.trash(t, op.back) : api.modifyLabels(t, op.add, op.remove))));
  const sendParts = (parts: Part[], inv: boolean) => Promise.all(parts.map((p) => send(p.targets, inv ? inverse(p.op) : p.op)));

  const describe = (targets: Thread[]) => (targets.length === 1 ? `"${targets[0].subject}"` : `${targets.length} conversations`);

  /** Changes conversations: at once on screen, then in Gmail; undone on failure. */
  async function perform(targets: Thread[], op: Op, verb: string | null) {
    if (targets.length === 0) return;
    await qc.cancelQueries({ queryKey: ["inbox"] });
    await qc.cancelQueries({ queryKey: ["starred"] });
    await qc.cancelQueries({ queryKey: ["snoozed"] });
    await qc.cancelQueries({ queryKey: ["label"] });
    await qc.cancelQueries({ queryKey: ["search"] });
    const { threads, selected, viewKey } = latest.current;
    // what Undo sends back must not put a conversation in the inbox that wasn't there
    const parts: Part[] = [];
    for (const g of groupByOp(targets, op)) {
      if (g.op.kind === "labels" && g.op.add.length === 0 && g.op.remove.length === 0) continue;
      parts.push({ targets: g.targets, op: g.op, removed: applyLocal(qc, g.targets, g.op) });
    }
    if (parts.length === 0) return;
    const removed = parts.flatMap((p) => p.removed);
    // the next row takes the place of a selected row that left this view
    const gone = new Set(removed.filter((r) => sameKey(r.qkey, viewKey)).map((r) => key(r.thread)));
    if (selected && gone.has(selected)) {
      setSelected(selectAfterRemove(threads.filter((t) => !gone.has(key(t))), threads.findIndex((t) => key(t) === selected)));
    }
    setMarked(new Set());
    const entry: Undo = { targets, parts, verb: verb ?? "" };
    if (verb) {
      undoStack.current.push(entry);
      notify(`${verb} ${describe(targets)}`, true);
    }
    try {
      await sendParts(parts, false);
      // a conversation just snoozed or woken changes what Snoozed shows
      void qc.invalidateQueries({ queryKey: ["snoozed"] });
    } catch (e) {
      for (const p of parts) revertLocal(qc, p.targets, p.op, p.removed);
      undoStack.current = undoStack.current.filter((u) => u !== entry);
      const what = verb ? verb.toLowerCase() : "update";
      fail(`op:${targets.map(key).join(",")}`, `Couldn't ${what === "update" ? "update" : `do that (${what})`} ${describe(targets)}: ${e}`);
    }
  }

  async function undo() {
    const u = undoStack.current.pop();
    if (!u) return;
    for (const p of u.parts) revertLocal(qc, p.targets, p.op, p.removed);
    setSelected(key(u.targets[0]));
    notify(`Undone for ${describe(u.targets)}`);
    try {
      await sendParts(u.parts, true);
    } catch (e) {
      for (const p of u.parts) applyLocal(qc, p.targets, p.op);
      fail(`undo:${u.targets.map(key).join(",")}`, `Couldn't undo: ${e}`);
    }
  }

  /** What a triage key acts on: the marked rows, or the selected one. */
  function targets(): Thread[] {
    const { threads, marked, current } = latest.current;
    const m = threads.filter((t) => marked.has(key(t)));
    return m.length ? m : current ? [current] : [];
  }

  /** The account a new mail or a label picker starts from: the mailbox's, the selected conversation's, or the first one signed in. */
  function defaultAccount(): string | undefined {
    const { mailbox, current, view } = latest.current;
    return (mailbox?.account ?? groupAccount(mailbox, view)) ?? current?.account ?? view?.accounts.find((a) => a.signedIn)?.email;
  }

  /** The label the list on screen shows; none for a search. */
  const viewLabel = () => (latest.current.search ? "" : latest.current.mailbox?.label?.id ?? "INBOX");
  /** Archiving from Snoozed ends the snooze too. */
  const archiveOp = (): Op => ({ kind: "labels", add: [], remove: viewLabel() === SNOOZED ? ["INBOX", SNOOZED] : ["INBOX"] });
  /** Archiving in Archive or the trash, or deleting in the trash, does nothing: say so. */
  function already(where: string): boolean {
    const at = viewLabel();
    if (at !== "TRASH" && at !== where) return false;
    const place = at === "TRASH" ? "the trash" : "the archive";
    notify(`Already in ${place}. Move it out with m`);
    return true;
  }

  /** Does a triage action on the targets, and remembers it for `.`. */
  function triage(a: Action, ts = targets()) {
    if (ts.length === 0) return;
    switch (a.kind) {
      case "archive":
        if (already(ARCHIVE)) return;
        perform(ts, archiveOp(), "Archived");
        break;
      case "trash":
        if (already("TRASH")) return;
        perform(ts, { kind: "trash", back: false }, "Deleted");
        break;
      case "move": {
        const account = oneAccount(ts);
        if (!account) return;
        const { labels, accounts } = latest.current;
        const label = findLabel(labels.get(account) ?? [], a.label);
        if (!label) {
          fail(`move:${a.label}`, `${accounts.get(account)?.name ?? account} has no label "${a.label}".`);
          return;
        }
        if (label.id === viewLabel()) return;
        perform(ts, moveOp(label.id, viewLabel()), `Moved to ${label.name}:`);
        break;
      }
      case "snooze":
        void snooze(ts, a);
        break;
      case "star":
        perform(ts, { kind: "labels", add: a.on ? ["STARRED"] : [], remove: a.on ? [] : ["STARRED"] }, a.on ? "Starred" : "Unstarred");
        break;
      case "unread": {
        const cur = latest.current.current;
        if (a.on && cur && ts.some((t) => key(t) === key(cur))) keptUnread.current = key(cur);
        perform(ts, { kind: "labels", add: a.on ? ["UNREAD"] : [], remove: a.on ? [] : ["UNREAD"] }, a.on ? "Marked unread" : "Marked read");
        break;
      }
    }
    lastAction.current = a;
  }
  /** Snoozes the targets: each account's label for the time, then the change like any other. */
  async function snooze(ts: Thread[], a: Extract<Action, { kind: "snooze" }>) {
    const at = a.at ?? stamp(choices().find((c) => c.id === a.when)?.at ?? new Date(NaN));
    if (at.includes("NaN")) {
      notify("That snooze time is not available today");
      return;
    }
    lastAction.current = { ...a, at: a.when === "date" ? at : undefined };
    for (const account of new Set(ts.map((t) => t.account))) {
      let label: Label;
      try {
        label = await api.snoozeLabel(account, at);
      } catch (e) {
        fail(`snooze:${account}`, `Couldn't snooze in ${accounts.get(account)?.name ?? account}: ${e}`);
        continue;
      }
      const mine = ts.filter((t) => t.account === account);
      void perform(mine, { kind: "labels", add: [label.id], remove: ["INBOX", SNOOZED] }, `Snoozed until ${untilText(at)}:`);
    }
  }
  function openSnoozePicker() {
    const ts = targets();
    if (ts.length) setPicker({ mode: "snooze", targets: ts });
  }
  /** `*`: marks every conversation in view from the selected one's sender, or unmarks them. */
  function markSender() {
    const { threads, current, marked } = latest.current;
    const email = current?.fromEmail;
    if (!email) return;
    const same = threads.filter((t) => t.fromEmail === email).map(key);
    const all = same.every((k) => marked.has(k));
    setMarked((m) => {
      const n = new Set(m);
      for (const k of same) {
        if (all) n.delete(k);
        else n.add(k);
      }
      return n;
    });
    notify(all ? `Unmarked ${same.length} from ${email}` : `Marked ${same.length} from ${email}`);
  }
  function repeat() {
    if (lastAction.current) triage(lastAction.current);
  }
  function onSnoozePick(pk: Extract<PickerState, { mode: "snooze" }>, when: When, at: Date) {
    setPicker(null);
    void snooze(pk.targets, { kind: "snooze", when, at: when === "date" ? stamp(at) : undefined });
  }
  function toggleStar() {
    const ts = targets();
    triage({ kind: "star", on: !(ts.length > 0 && ts.every((t) => t.starred)) }, ts);
  }
  function toggleUnread() {
    const ts = targets();
    triage({ kind: "unread", on: !(ts.length > 0 && ts.every((t) => t.unread)) }, ts);
  }
  /** Targets must share an account to get one of its labels. */
  function oneAccount(ts: Thread[]): string | null {
    const accts = new Set(ts.map((t) => t.account));
    if (accts.size === 1) return ts[0].account;
    if (accts.size > 1) fail("label", "The marked conversations are in different accounts. Move them one account at a time.");
    return null;
  }
  function moveTo(ts: Thread[], label: Label) {
    if (label.id === viewLabel()) return;
    lastAction.current = { kind: "move", label: label.name };
    perform(ts, moveOp(label.id, viewLabel()), `Moved to ${label.name}:`);
  }
  function moveByKey(k: string) {
    const { labelKeys, labels, accounts } = latest.current;
    const ts = targets();
    const account = oneAccount(ts);
    const name = labelKeys[k];
    if (!account || !name) return;
    const label = findLabel(labels.get(account) ?? [], name);
    if (!label) {
      fail(`labelkey:${k}`, `${accounts.get(account)?.name ?? account} has no label "${name}" (M ${k} in the config).`);
      return;
    }
    moveTo(ts, label);
  }
  function openMovePicker() {
    const ts = targets();
    const account = oneAccount(ts);
    if (account) setPicker({ mode: "move", account, targets: ts });
  }
  function openGoPicker() {
    const account = defaultAccount();
    if (account) setPicker({ mode: "go", account });
  }
  async function onPick(p: PickResult<Label>) {
    const pk = picker;
    setPicker(null);
    if (!pk || pk.mode === "snooze") return;
    let label: Label;
    if ("create" in p) {
      try {
        label = await api.createLabel(pk.account, p.create);
        qc.invalidateQueries({ queryKey: ["labels", pk.account] });
      } catch (e) {
        fail("label-create", `Couldn't create the label "${p.create}": ${e}`);
        return;
      }
    } else {
      label = p.item;
    }
    if (pk.mode === "move") moveTo(pk.targets, label);
    else setMailbox({ account: pk.account, label });
  }

  // ---- Composer: see useComposer ----

  const composer = useComposer({ status, selection: () => latest.current.selected, leaveReader: () => setReading(false) });
  const { compose, composeStatus, updateDraft, closeCompose, sendCompose, attach, startCompose } = composer;
  const myEmails = (view?.accounts ?? []).map((a) => a.email);

  function composeNew() {
    const account = defaultAccount();
    if (account) void startCompose(newDraft(account), "to");
  }
  function composeReply(i?: number, forward = false) {
    const { conversation, focusMsg } = latest.current;
    const m = conversation?.messages[i ?? focusMsg] ?? conversation?.messages.at(-1);
    if (!conversation || !m) return;
    void startCompose(forward ? forwardDraft(conversation, m) : replyDraft(conversation, m, myEmails), forward ? "to" : "body");
  }
  async function continueDraft() {
    const t = latest.current.current;
    if (!t) return;
    try {
      const d = await api.openDraft(t);
      if (d) void startCompose(d, "body");
      else notify("No draft found in this conversation");
    } catch (e) {
      fail("draft-open", `Couldn't open the draft: ${e}`);
    }
  }

  // Moving to another conversation or mailbox closes the composer, saved.
  useEffect(() => {
    composer.closeUnlessAt(selected);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selected, mailbox]);

  function runSearch() {
    const query = searchText.trim();
    if (!query) return clearSearch();
    setSearch({ query, account: latest.current.mailbox?.account ?? null });
    setMarked(new Set());
    setReading(false);
    searchRef.current?.blur();
  }
  function clearSearch() {
    setSearch(null);
    setSearchText("");
    setMarked(new Set());
    searchRef.current?.blur();
  }

  /** A group's mailbox: the current one's group, or the next group when already there. */
  function goToGroup(box: (group: string) => Mailbox) {
    const { mailbox, current, view } = latest.current;
    const groups = [...new Set((view?.accounts ?? []).filter((a) => a.signedIn).map((a) => a.group))];
    if (groups.length === 0) return;
    const mine = mailbox?.account === null ? mailbox.group : view?.accounts.find((a) => a.email === (mailbox?.account ?? current?.account))?.group;
    const i = mine === undefined ? -1 : groups.indexOf(mine);
    const here = mailbox && i >= 0 && JSON.stringify(mailbox) === JSON.stringify(box(groups[i]));
    setMailbox(box(groups[here ? (i + 1) % groups.length : Math.max(i, 0)]));
  }

  /** Asks Gmail again for the list on screen, and the labels. */
  function refresh() {
    const { search, mailbox } = latest.current;
    if (search) void searchView.refetch();
    else if (isStarredBox(mailbox)) void starredView.refetch();
    else if (isSnoozedBox(mailbox)) void snoozedView.refetch();
    else if (mailbox?.label) void labelView.refetch();
    else void inbox.refetch();
    void qc.invalidateQueries({ queryKey: ["labels"] });
  }

  const keptUnread = useRef<string | null>(null);
  // Read after a few seconds on screen, or at once when opened with Enter.
  // A conversation you just marked unread stays unread while it's selected.
  useEffect(() => {
    if (!current?.unread || !conversation) return;
    if (keptUnread.current === key(current)) return;
    const read = () => perform([current], { kind: "labels", add: [], remove: ["UNREAD"] }, null);
    if (reading) {
      read();
      return;
    }
    const t = setTimeout(read, READ_AFTER_MS);
    return () => clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [current?.account, current?.id, current?.unread, conversation, reading]);
  useEffect(() => {
    if (current && keptUnread.current !== key(current)) keptUnread.current = null;
  }, [current]);

  const setImages = useMutation({
    mutationFn: ({ sender, on }: { sender: string; on: boolean }) => api.setImages(sender, on),
    onSuccess: (allowed, { sender, on }) => {
      qc.setQueryData(["imagesAllowed"], allowed);
      notify(`Images ${on ? "on" : "off"} for ${sender}`);
    },
    onError: (e) => fail("images", `Couldn't save the images choice: ${e}`),
  });

  const openLink = useCallback((url: string) => {
    api.openLink(cleanUrl(url)).catch((e) => fail("link", `Couldn't open the link: ${e}`));
  }, [fail]);

  const openAttachment = useCallback((account: string, a: Attachment) => {
    api.openAttachment(account, a).catch((e) => fail(`open:${a.attachmentId}`, `Couldn't open ${a.filename}: ${e}`));
  }, [fail]);

  const downloadAll = useCallback((c: Conversation) => {
    const all = c.messages.flatMap((m) => m.attachments);
    if (all.length === 0) {
      notify("No attachments in this conversation");
      return;
    }
    notify(`Downloading ${all.length} ${all.length === 1 ? "file" : "files"}…`);
    api.downloadAttachments(c.account, all).then(
      (saved) => notify(`Saved ${saved.length === 1 ? saved[0] : `${saved.length} files`} to Downloads`),
      (e) => fail("download", `Couldn't download the attachments: ${e}`),
    );
  }, [fail, notify]);

  const reloadConfig = useCallback(async () => {
    const v = await api.reloadConfig();
    qc.setQueryData(["app"], v);
    qc.invalidateQueries({ queryKey: ["inbox"] });
    notify(v.error ? "Config has an error" : "Config reloaded");
  }, [qc, notify]);

  const signIn = useCallback(
    async (email: string) => {
      setSigningIn(email);
      clearFailure(`signin:${email}`);
      try {
        qc.setQueryData(["app"], await api.signIn(email));
        qc.invalidateQueries({ queryKey: ["inbox"] });
      } catch (e) {
        fail(`signin:${email}`, `${accounts.get(email)?.name ?? email}: ${e}`);
      } finally {
        setSigningIn(null);
      }
    },
    [accounts, qc, fail],
  );

  // Keys see the latest state through a ref, so they are bound once
  // (again when the config's label keys change).
  const state = { search, threads, selected, current, conversation, reading, pane, focusMsg, imagesAllowed, marked, mailbox, viewKey,
    labels, labelKeys, accounts, view, reloadConfig, setImages, openAttachment, downloadAll };
  const latest = useRef(state);
  latest.current = state;
  const overlay = useRef(false);
  overlay.current = picker !== null || help;
  const labelKeyList = Object.keys(labelKeys).sort().join("\n");
  useEffect(
    () =>
      bindKeys(window, {
        next: () => (inSidebar() ? sidebarKeys.current?.move(1) : latest.current.reading ? reader.move(1) : move(1)),
        prev: () => (inSidebar() ? sidebarKeys.current?.move(-1) : latest.current.reading ? reader.move(-1) : move(-1)),
        first: () => (inSidebar() ? sidebarKeys.current?.jump(0) : jump(0)),
        last: () => (inSidebar() ? sidebarKeys.current?.jump(-1) : jump(-1)),
        halfDown: () => (latest.current.reading ? reader.scrollHalf(1) : move(HALF_PAGE)),
        halfUp: () => (latest.current.reading ? reader.scrollHalf(-1) : move(-HALF_PAGE)),
        back: () => {
          if (overlay.current) {
            setHelp(false);
            setPicker(null);
          } else if (latest.current.pane !== "list") setPane("list");
          else if (latest.current.marked.size) setMarked(new Set());
          else if (latest.current.search) clearSearch();
        },
        left: () => {
          const { pane } = latest.current;
          if (pane === "reader") setPane("list");
          else if (pane === "list") {
            sidebarKeys.current?.reset();
            setPane("sidebar");
          }
        },
        right: () => {
          const { pane, current, mailbox } = latest.current;
          // a mailbox opens, and the keys move to its list
          if (pane === "sidebar") {
            if (sidebarKeys.current?.open()) setPane("list");
          } else if (pane === "list" && current) {
            // in Drafts, l goes straight to writing
            if (current.draft && mailbox?.label?.id === "DRAFT") void continueDraft();
            else setReading(true);
          } else if (pane === "reader") reader.foldFocused();
        },
        search: () => {
          setReading(false);
          searchRef.current?.focus();
          searchRef.current?.select();
        },
        allInboxes: () => setMailbox(null),
        allStarred: () => setMailbox(ALL_STARRED),
        allSnoozed: () => setMailbox(ALL_SNOOZED),
        groupInbox: () => goToGroup(groupInbox),
        groupStarred: () => goToGroup(groupStarred),
        groupSnoozed: () => goToGroup(groupSnoozed),
        accountInbox: (n) => {
          const a = latest.current.view?.accounts[n];
          if (a) setMailbox({ account: a.email });
        },
        goToLabel: () => openGoPicker(),
        scrollDown: () => reader.scrollBy(SCROLL_STEP),
        scrollUp: () => reader.scrollBy(-SCROLL_STEP),
        pageDown: () => reader.scrollPage(1),
        pageUp: () => reader.scrollPage(-1),
        images: () => toggleImages(),
        openInGmail: () => openInGmail(),
        openAttachments: () => {
          const { conversation, focusMsg, openAttachment } = latest.current;
          const m = conversation?.messages[focusMsg];
          for (const a of m?.attachments ?? []) openAttachment(conversation!.account, a);
        },
        downloadAll: () => {
          const { conversation, downloadAll } = latest.current;
          if (conversation) downloadAll(conversation);
        },
        archive: () => triage({ kind: "archive" }),
        trash: () => triage({ kind: "trash" }),
        move: () => openMovePicker(),
        moveByKey: (k) => moveByKey(k),
        repeat: () => repeat(),
        star: () => toggleStar(),
        snooze: () => openSnoozePicker(),
        unread: () => toggleUnread(),
        mark: () => {
          const { current } = latest.current;
          if (!current) return;
          setMarked((m) => {
            const n = new Set(m);
            if (n.has(key(current))) n.delete(key(current));
            else n.add(key(current));
            return n;
          });
          move(1);
        },
        markSender: () => markSender(),
        undo: () => undo(),
        compose: () => composeNew(),
        refresh: () => refresh(),
        reply: () => composeReply(),
        forward: () => composeReply(undefined, true),
        help: () => setHelp((h) => !h),
        reloadConfig: () => latest.current.reloadConfig(),
      }, labelKeyList ? labelKeyList.split("\n") : [], () => overlay.current),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [labelKeyList],
  );
  function inSidebar() {
    return latest.current.pane === "sidebar";
  }
  function move(d: number) {
    const { threads, selected } = latest.current;
    if (threads.length === 0) return;
    const i = threads.findIndex((t) => key(t) === selected);
    setSelected(key(threads[Math.max(0, Math.min(threads.length - 1, i + d))]));
  }
  function jump(i: number) {
    const { threads, reading } = latest.current;
    if (reading) reader.jump(i);
    else if (threads.length) setSelected(key(threads.at(i)!));
  }
  /** Remote images allowed or not for the sender of the selected message, remembered. */
  function toggleImages() {
    const { conversation, focusMsg, imagesAllowed, setImages } = latest.current;
    const m = conversation?.messages[focusMsg];
    if (!m?.fromEmail) return;
    setImages.mutate({ sender: m.fromEmail, on: !imagesAllowed.has(m.fromEmail) });
  }
  function openInGmail() {
    const t = latest.current.current;
    if (t) api.openInGmail(t).catch((e) => fail("gmail", `Couldn't open Gmail: ${e}`));
  }

  const listLoading = anySignedIn && (search ? searchView.isLoading : mailbox?.label ? mailboxView.isLoading : !synced.current);
  // Red lines: config errors, per-account fetch problems, failed actions.
  const errors: ErrorLine[] = [];
  if (inbox.error) errors.push({ id: "inbox", text: `Couldn't load the inbox: ${inbox.error}` });
  for (const p of inbox.data?.problems ?? []) {
    const name = accounts.get(p.account)?.name ?? p.account;
    errors.push({
      id: `problem:${p.account}`,
      text: `${name}: ${p.message}`,
      action: p.signIn ? { label: "Sign in", run: () => signIn(p.account), tip: `Sign in as ${p.account} in your browser` } : undefined,
    });
  }
  if (search && searchView.error) {
    errors.push({ id: "search", text: `Search failed: ${searchView.error}`,
      action: { label: "Retry", run: () => searchView.refetch(), tip: "Search again" } });
  }
  for (const p of search ? (searchView.data?.problems ?? []) : []) {
    errors.push({ id: `search:${p.account}`, text: `Search in ${accounts.get(p.account)?.name ?? p.account}: ${p.message}` });
  }
  for (const p of snoozedBox && !search ? (snoozedView.data?.problems ?? []).filter((p) => !scope || scope.has(p.account)) : []) {
    errors.push({ id: `snoozed:${p.account}`, text: `Snoozed in ${accounts.get(p.account)?.name ?? p.account}: ${p.message}` });
  }
  for (const p of allStarred && !search ? (starredView.data?.problems ?? []).filter((p) => !scope || scope.has(p.account)) : []) {
    errors.push({ id: `starred:${p.account}`, text: `Starred in ${accounts.get(p.account)?.name ?? p.account}: ${p.message}` });
  }
  if (mailboxView.error && mailbox?.label) {
    errors.push({ id: "label", text: `Couldn't load ${mailbox.label.name}: ${mailboxView.error}`,
      action: { label: "Retry", run: () => mailboxView.refetch(), tip: "Load the label again" } });
  }
  if (conversationQuery.error && shown && current && key(shown) === key(current)) {
    errors.push({ id: "thread", text: `Couldn't load "${current.subject}": ${conversationQuery.error}`,
      action: { label: "Retry", run: () => conversationQuery.refetch(), tip: "Load the conversation again" } });
  }
  errors.push(...failures);

  if (!view || folded.isPending) return <div className="app" />;

  const currentAccount = current ? accounts.get(current.account) : undefined;
  const focusedSender = conversation?.messages[focusMsg]?.fromEmail || null;
  const mailboxName = mailbox?.account ? accounts.get(mailbox.account)?.name ?? mailbox.account : "";
  const title = search
    ? `“${search.query}” in ${search.account ? accounts.get(search.account)?.name ?? search.account : "all accounts"}`
    : mailbox === null ? "All inboxes"
    : mailbox.account === null ? mailbox.label?.name ?? `${mailbox.group} inbox` : mailbox.label ? `${mailbox.label.name} · ${mailboxName}` : `${mailboxName} inbox`;
  const marks = threads.filter((t) => marked.has(key(t))).length;
  const which = marks ? ` ${marks} marked` : "";

  // An empty inbox fills the stage (list and reader) with the skyline.
  const calm = !search && !mailbox?.label && !compose && !listLoading && threads.length === 0 && errors.length === 0;

  return (
    <div className="app">
      <Tooltip />
      <TitleBar searching={!!search} text={searchText} inputRef={searchRef} onText={setSearchText} onSearch={runSearch}
        onClearSearch={clearSearch} onCompose={composeNew} onHelp={() => setHelp(true)} onReloadConfig={reloadConfig} />

      {view.error ? (
        <div className="notice">
          <p className="err">loft can't use its config.</p>
          <p><code>{view.error}</code></p>
          <p>Fix <code>{view.configPath}</code> and press <span className="kbd">Cmd-r</span>.</p>
        </div>
      ) : (
        <div className="columns">
          <Sidebar accounts={view.accounts} colors={colors} counts={counts} total={all.length} labels={labels} mailbox={mailbox}
            onSelect={(m) => { setMailbox(m); setPane("list"); }} onSignIn={signIn} signingIn={signingIn}
            initialFolded={folded.data ?? []} active={pane === "sidebar"} keys={sidebarKeys} />
          <div className={`stage${calm ? " is-calm" : ""}`}>
          <ThreadList active={pane === "list"} title={title} threads={threads} selected={selected} marked={marked}
            empty={search ? "No conversations match" : mailbox?.label ? "Nothing here" : "Nothing in flight"}
            onSelect={(k) => { setSelected(k); setReading(false); }}
            accounts={accounts} colors={colors} loading={listLoading}
            refreshing={anySignedIn && (search ? searchView.isFetching : mailbox?.label ? mailboxView.isFetching : inbox.isFetching)}
            onRefresh={refresh}>
            <Status note={note} errors={errors} />
          </ThreadList>
          <main className={`pane${pane === "reader" ? " is-active" : ""}`}>
            {compose ? (
              <Composer key={compose.id} draft={compose.draft}
                accounts={view.accounts.filter((a) => a.signedIn)} status={composeStatus} focus={compose.focus}
                onChange={updateDraft}
                onRemoveAttachment={(i) => updateDraft({ attachments: compose.draft.attachments.filter((_, j) => j !== i) })}
                actions={{ send: () => void sendCompose(), close: () => void closeCompose(), attach: () => void attach() }} />
            ) : (<>
            <Toolbar current={current} conversation={conversation} which={which} sender={focusedSender} imagesAllowed={imagesAllowed}
              onArchive={() => triage({ kind: "archive" })} onTrash={() => triage({ kind: "trash" })} onMove={openMovePicker}
              onStar={toggleStar} onSnooze={openSnoozePicker} onUnread={toggleUnread} onUndo={undo}
              onReply={() => composeReply()} onForward={() => composeReply(undefined, true)}
              onImages={toggleImages} onDownloadAll={() => conversation && downloadAll(conversation)} onOpenInGmail={openInGmail} />
            {current ? (
              <Reader conversation={conversation} subject={current.subject}
                chip={currentAccount ? { text: `${currentAccount.group} · ${currentAccount.name}`, color: colors.get(currentAccount.group) } : null}
                open={openMsgs} focused={focusMsg} imagesAllowed={imagesAllowed} reading={reading}
                onToggle={reader.toggle}
                onFocus={(i) => { setFocusMsg(i); setReading(true); }}
                onOpenLink={openLink}
                onOpenAttachment={(a) => openAttachment(current.account, a)}
                onDownloadAll={() => conversation && downloadAll(conversation)}
                hasDraft={current.draft} onContinueDraft={() => void continueDraft()}
                onReply={(i) => composeReply(i)} onForward={(i) => composeReply(i, true)}
                scrollRef={scrollRef} />
            ) : (
              <div className="pane-body">
                <p className="muted">{anySignedIn ? "Nothing selected." : "Sign in to an account in the sidebar to see its inbox."}</p>
              </div>
            )}
            </>)}
          </main>
          {calm && (
            <div className="calm" role="status">
              <img src={bird} alt="" width={128} height={128} />
              <p>Nothing in flight</p>
            </div>
          )}
          </div>
        </div>
      )}
      {picker?.mode === "snooze" && (
        <SnoozePicker title={`Snooze ${describe(picker.targets)} until`} onPick={(w, at) => onSnoozePick(picker, w, at)} onClose={() => setPicker(null)} />
      )}
      {picker && picker.mode !== "snooze" && (
        <Picker<Label> title={picker.mode === "move" ? `Move to label in ${accounts.get(picker.account)?.name ?? picker.account}` : `Go to a label in ${accounts.get(picker.account)?.name ?? picker.account}`}
          items={picker.mode === "move" ? [INBOX_LABEL, ...(labels.get(picker.account) ?? [])] : labels.get(picker.account) ?? []} allowCreate={picker.mode === "move"} onPick={onPick} onClose={() => setPicker(null)} />
      )}
      {help && <CheatSheet labelKeys={labelKeys} onClose={() => setHelp(false)} />}
    </div>
  );
}
