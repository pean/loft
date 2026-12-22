import { cleanUrl } from "./mail";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useMutation, useQueries, useQuery, useQueryClient, type QueryKey } from "@tanstack/react-query";
import { api, type Account, type AppView, type Attachment, type Conversation, type Draft, type Inbox, type Label, type Thread } from "./api";
import { groupColors } from "./format";
import { applyFlags, ARCHIVE, findLabel, groupByOp, inverse, key, moveOp, remove, removesFrom, restore, selectAfterRemove, visible, type Op } from "./inbox";
import { bindKeys } from "./keymap";
import { Icon } from "./components/Icon";
import { ALL_STARRED, Sidebar, type Mailbox, type SidebarKeys } from "./components/Sidebar";
import { ThreadList } from "./components/ThreadList";
import { Status, type ErrorLine, type Note } from "./components/Status";
import { Reader } from "./components/Reader";
import { Tooltip } from "./components/Tooltip";
import { Picker, type Pick as PickResult } from "./components/Picker";
import { CheatSheet } from "./components/CheatSheet";
import { Composer } from "./components/Composer";
import bird from "./assets/bird.png";
import { forwardDraft, isEmpty, newDraft, render, replyDraft } from "./compose";

const NOTE_MS = 4000;
/** Wait before loading a conversation, so j/k through the list stays cheap. */
const SHOW_DELAY_MS = 150;
/** Like Gmail: a conversation on screen this long counts as read. */
const READ_AFTER_MS = 3000;
const SCROLL_STEP = 60;
/** What Space and Ctrl-f leave of the last screen in view. */
const PAGE_OVERLAP = 60;

/** A row that left a list, and where it was, so undo can put it back. */
interface Removed {
  qkey: QueryKey;
  thread: Thread;
  index: number;
}

/** Conversations that one op applies to alike, with what left the lists. */
interface Part {
  targets: Thread[];
  op: Op;
  removed: Removed[];
}

interface Undo {
  targets: Thread[];
  parts: Part[];
  verb: string;
}

/** A triage action as meant, so `.` repeats the result, not a toggle. */
type Action =
  | { kind: "archive" }
  | { kind: "trash" }
  | { kind: "move"; label: string }
  | { kind: "star"; on: boolean }
  | { kind: "unread"; on: boolean };

/** Gmail's own label for the inbox; the label list only holds your own. */
const INBOX_LABEL: Label = { id: "INBOX", name: "Inbox" };

type PickerState =
  | { mode: "move"; account: string; targets: Thread[] }
  | { mode: "go"; account: string };

/** Autosave to Drafts after this long without typing. */
const AUTOSAVE_MS = 5000;

interface Compose {
  draft: Draft;
  focus: "to" | "body";
  /** The selection when it opened: moving away from it closes and saves. */
  anchor: string | null;
}

const sameKey = (a: QueryKey, b: QueryKey) => JSON.stringify(a) === JSON.stringify(b);
/** Rows moved by Ctrl-d / Ctrl-u. */
const HALF_PAGE = 8;

export function App() {
  const qc = useQueryClient();
  const app = useQuery({ queryKey: ["app"], queryFn: api.appState });
  const folded = useQuery({ queryKey: ["folded"], queryFn: api.folded, staleTime: Infinity, retry: false });
  const view: AppView | undefined = app.data;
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
    refetchInterval: (view?.pollSeconds ?? 60) * 1000,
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
  const [note, setNote] = useState<Note | null>(null);
  const [failures, setFailures] = useState<ErrorLine[]>([]);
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
  const [openMsgs, setOpenMsgs] = useState<Set<string>>(new Set());
  const [focusMsg, setFocusMsg] = useState(0);
  const scrollRef = useRef<HTMLDivElement | null>(null);

  const accounts = useMemo(() => new Map((view?.accounts ?? []).map((a) => [a.email, a] as [string, Account])), [view]);
  const colors = useMemo(() => groupColors((view?.accounts ?? []).map((a) => a.group)), [view]);
  const all = inbox.data?.threads ?? [];
  const labelView = useQuery({
    queryKey: ["label", mailbox?.account, mailbox?.label?.id],
    queryFn: () => api.labelThreads(mailbox!.account!, mailbox!.label!.id),
    enabled: !!mailbox?.account && !!mailbox.label,
    retry: false,
    refetchInterval: (view?.pollSeconds ?? 60) * 1000,
  });
  // All starred: the one mailbox besides the inbox that spans the accounts.
  const allStarred = mailbox !== null && mailbox.account === null;
  const starredView = useQuery({
    queryKey: ["starred"],
    queryFn: api.starred,
    enabled: allStarred,
    retry: false,
    refetchInterval: (view?.pollSeconds ?? 60) * 1000,
  });
  const mailboxView = allStarred ? starredView : labelView;
  const searchKey: QueryKey = ["search", search?.account ?? "", search?.query ?? ""];
  const searchView = useQuery({
    queryKey: searchKey,
    queryFn: () => api.search(search!.query, search!.account),
    enabled: !!search,
    retry: false,
    staleTime: 60 * 1000,
  });
  const viewKey: QueryKey = search ? searchKey : allStarred ? ["starred"] : mailbox?.label ? ["label", mailbox.account, mailbox.label.id] : ["inbox"];
  const threads = search
    ? (searchView.data?.threads ?? [])
    : allStarred ? (starredView.data?.threads ?? [])
    : mailbox?.label ? (labelView.data ?? []) : visible(all, mailbox?.account ?? null);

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

  // The conversation on screen: loaded once the selection rests, and again
  // only when the thread changes (new message).
  const [shown, setShown] = useState<Thread | null>(null);
  useEffect(() => {
    const t = setTimeout(() => setShown(current), SHOW_DELAY_MS);
    return () => clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [current?.account, current?.id, current?.date, current?.count]);
  const conversationQuery = useQuery({
    queryKey: ["thread", shown?.account, shown?.id, shown?.date, shown?.count],
    queryFn: () => api.thread(shown!),
    enabled: !!shown,
    staleTime: Infinity,
    retry: false,
  });
  const conversation: Conversation | null =
    current && conversationQuery.data?.id === current.id && conversationQuery.data.account === current.account
      ? conversationQuery.data
      : null;

  // A newly shown conversation opens its unread messages and the newest one.
  useEffect(() => {
    if (!conversation) return;
    const ms = conversation.messages;
    const open = new Set(ms.filter((m) => m.unread).map((m) => m.id));
    if (ms.length) open.add(ms[ms.length - 1].id);
    setOpenMsgs(open);
    const firstUnread = ms.findIndex((m) => m.unread);
    setFocusMsg(firstUnread >= 0 ? firstUnread : Math.max(0, ms.length - 1));
    scrollRef.current?.scrollTo?.({ top: 0 });
  }, [conversation?.id, conversation?.account]);

  const imagesQuery = useQuery({ queryKey: ["imagesAllowed"], queryFn: api.imagesAllowed, staleTime: Infinity });
  const imagesAllowed = useMemo(() => new Set(imagesQuery.data ?? []), [imagesQuery.data]);

  useEffect(() => {
    if (!note) return;
    const t = setTimeout(() => setNote(null), NOTE_MS);
    return () => clearTimeout(t);
  }, [note]);

  const fail = useCallback((id: string, text: string, action?: ErrorLine["action"]) => {
    setFailures((f) => [...f.filter((x) => x.id !== id), { id, text, action }]);
  }, []);
  const clearFailure = (id: string) => setFailures((f) => f.filter((x) => x.id !== id));

  // ---- Triage: one engine for archive, delete, star, unread and labels ----

  /** Every list in the cache that a change can touch, with the label it shows. */
  function lists(): { qkey: QueryKey; label: string; account?: string }[] {
    const out: { qkey: QueryKey; label: string; account?: string }[] = [
      { qkey: ["inbox"], label: "INBOX" },
      { qkey: ["starred"], label: "STARRED" },
    ];
    for (const [qkey] of qc.getQueriesData<Thread[]>({ queryKey: ["label"] })) {
      out.push({ qkey, account: qkey[1] as string, label: qkey[2] as string });
    }
    // search results stay through archive and labels, like in Gmail; only delete takes them out
    for (const [qkey] of qc.getQueriesData<Inbox>({ queryKey: ["search"] })) out.push({ qkey, label: "" });
    return out;
  }
  const inboxShaped = (qkey: QueryKey) => ["inbox", "starred", "search"].includes(qkey[0] as string);
  const getList = (qkey: QueryKey): Thread[] | undefined =>
    inboxShaped(qkey) ? qc.getQueryData<Inbox>(qkey)?.threads : qc.getQueryData<Thread[]>(qkey);
  const setList = (qkey: QueryKey, list: Thread[]) =>
    inboxShaped(qkey)
      ? qc.setQueryData<Inbox>(qkey, (old) => (old ? { ...old, threads: list } : old))
      : qc.setQueryData<Thread[]>(qkey, list);

  /** Applies a change to the lists on screen; returns what left which list. */
  function applyLocal(targets: Thread[], op: Op): Removed[] {
    const removed: Removed[] = [];
    for (const l of lists()) {
      let list = getList(l.qkey);
      if (!list) continue;
      for (const t of targets) {
        if (removesFrom(op, l.label) && (!l.account || l.account === t.account)) {
          const r = remove(list, t);
          if (r.index >= 0) {
            removed.push({ qkey: l.qkey, thread: list[r.index], index: r.index });
            list = r.list;
          }
        } else {
          list = list.map((x) => (key(x) === key(t) ? applyFlags(x, op) : x));
        }
      }
      setList(l.qkey, list);
    }
    return removed;
  }

  /** Takes a change back off the lists on screen. */
  function revertLocal(targets: Thread[], op: Op, removed: Removed[]) {
    const inv = inverse(op);
    const want = new Set(targets.map(key));
    for (const l of lists()) {
      const list = getList(l.qkey);
      if (list) setList(l.qkey, list.map((x) => (want.has(key(x)) ? applyFlags(x, inv) : x)));
    }
    for (const r of [...removed].reverse()) {
      setList(r.qkey, restore(getList(r.qkey) ?? [], r.thread, r.index));
    }
  }

  const send = (targets: Thread[], op: Op) =>
    Promise.all(targets.map((t) => (op.kind === "trash" ? api.trash(t, op.back) : api.modifyLabels(t, op.add, op.remove))));
  const sendParts = (parts: Part[], inv: boolean) => Promise.all(parts.map((p) => send(p.targets, inv ? inverse(p.op) : p.op)));

  const describe = (targets: Thread[]) => (targets.length === 1 ? `"${targets[0].subject}"` : `${targets.length} conversations`);

  /** Changes conversations: at once on screen, then in Gmail; undone on failure. */
  async function perform(targets: Thread[], op: Op, verb: string | null) {
    if (targets.length === 0) return;
    await qc.cancelQueries({ queryKey: ["inbox"] });
    await qc.cancelQueries({ queryKey: ["starred"] });
    await qc.cancelQueries({ queryKey: ["label"] });
    await qc.cancelQueries({ queryKey: ["search"] });
    const { threads, selected, viewKey } = latest.current;
    // what Undo sends back must not put a conversation in the inbox that wasn't there
    const parts: Part[] = [];
    for (const g of groupByOp(targets, op)) {
      if (g.op.kind === "labels" && g.op.add.length === 0 && g.op.remove.length === 0) continue;
      parts.push({ targets: g.targets, op: g.op, removed: applyLocal(g.targets, g.op) });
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
      setNote({ id: Date.now(), text: `${verb} ${describe(targets)}`, undo: true });
    }
    try {
      await sendParts(parts, false);
    } catch (e) {
      for (const p of parts) revertLocal(p.targets, p.op, p.removed);
      undoStack.current = undoStack.current.filter((u) => u !== entry);
      const what = verb ? verb.toLowerCase() : "update";
      fail(`op:${targets.map(key).join(",")}`, `Couldn't ${what === "update" ? "update" : `do that (${what})`} ${describe(targets)}: ${e}`);
    }
  }

  async function undo() {
    const u = undoStack.current.pop();
    if (!u) return;
    for (const p of u.parts) revertLocal(p.targets, p.op, p.removed);
    setSelected(key(u.targets[0]));
    setNote({ id: Date.now(), text: `Undone for ${describe(u.targets)}` });
    try {
      await sendParts(u.parts, true);
    } catch (e) {
      for (const p of u.parts) applyLocal(p.targets, p.op);
      fail(`undo:${u.targets.map(key).join(",")}`, `Couldn't undo: ${e}`);
    }
  }

  /** What a triage key acts on: the marked rows, or the selected one. */
  function targets(): Thread[] {
    const { threads, marked, current } = latest.current;
    const m = threads.filter((t) => marked.has(key(t)));
    return m.length ? m : current ? [current] : [];
  }

  /** The label the list on screen shows; none for a search. */
  const viewLabel = () => (latest.current.search ? "" : latest.current.mailbox?.label?.id ?? "INBOX");
  /** Archiving in Archive or the trash, or deleting in the trash, does nothing: say so. */
  function already(where: string): boolean {
    const at = viewLabel();
    if (at !== "TRASH" && at !== where) return false;
    const place = at === "TRASH" ? "the trash" : "the archive";
    setNote({ id: Date.now(), text: `Already in ${place}. Move it out with m` });
    return true;
  }
  const archiveOp: Op = { kind: "labels", add: [], remove: ["INBOX"] };

  /** Does a triage action on the targets, and remembers it for `.`. */
  function triage(a: Action, ts = targets()) {
    if (ts.length === 0) return;
    switch (a.kind) {
      case "archive":
        if (already(ARCHIVE)) return;
        perform(ts, archiveOp, "Archived");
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
    setNote({ id: Date.now(), text: all ? `Unmarked ${same.length} from ${email}` : `Marked ${same.length} from ${email}` });
  }
  function repeat() {
    if (lastAction.current) triage(lastAction.current);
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
    const { mailbox, current, view } = latest.current;
    const account = mailbox?.account ?? current?.account ?? view?.accounts.find((a) => a.signedIn)?.email;
    if (account) setPicker({ mode: "go", account });
  }
  async function onPick(p: PickResult<Label>) {
    const pk = picker;
    setPicker(null);
    if (!pk) return;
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

  // ---- Composer: saved to Gmail Drafts on close, on leaving, and while idle ----

  const [compose, setComposeState] = useState<Compose | null>(null);
  const [composeStatus, setComposeStatus] = useState("");
  const composeRef = useRef<Compose | null>(null);
  const setCompose = (c: Compose | null) => {
    composeRef.current = c;
    setComposeState(c);
  };
  const saving = useRef<Promise<unknown>>(Promise.resolve());
  const autosave = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const myEmails = (view?.accounts ?? []).map((a) => a.email);

  function updateDraft(patch: Partial<Draft>) {
    const c = composeRef.current;
    if (!c) return;
    setCompose({ ...c, draft: { ...c.draft, ...patch } });
    setComposeStatus("");
    clearTimeout(autosave.current);
    autosave.current = setTimeout(() => void saveDraft().catch(() => {}), AUTOSAVE_MS);
  }

  /** Saves what the composer holds now; one save at a time. */
  function saveDraft(): Promise<void> {
    const next = saving.current.catch(() => {}).then(async () => {
      const c = composeRef.current;
      if (!c || isEmpty(c.draft)) return;
      setComposeStatus("Saving…");
      const draft = c.draft;
      const id = await api.saveDraft({ ...draft, html: render(draft.text) });
      const now = composeRef.current;
      if (now && now.draft === draft) setCompose({ ...now, draft: { ...draft, draftId: id } });
      else if (now && now.draft.draftId === draft.draftId) setCompose({ ...now, draft: { ...now.draft, draftId: id } });
      setComposeStatus("Saved to Drafts");
    });
    saving.current = next;
    return next;
  }

  async function closeCompose() {
    const c = composeRef.current;
    if (!c) return;
    clearTimeout(autosave.current);
    if (isEmpty(c.draft)) {
      setCompose(null);
      return;
    }
    try {
      await saveDraft();
      setCompose(null);
      clearFailure("draft");
      setNote({ id: Date.now(), text: "Saved to Drafts" });
      qc.invalidateQueries({ queryKey: ["inbox"] });
    } catch (e) {
      setComposeStatus("");
      fail("draft", `Couldn't save the draft: ${e}`, { label: "Retry", run: () => void closeCompose(), tip: "Save to Drafts again" });
    }
  }

  const sending = useRef(false);
  async function sendCompose() {
    if (sending.current) return;
    sending.current = true;
    try {
      await sendOnce();
    } finally {
      sending.current = false;
    }
  }
  async function sendOnce() {
    clearTimeout(autosave.current);
    await saving.current.catch(() => {});
    const c = composeRef.current;
    if (!c) return;
    setComposeStatus("Sending…");
    try {
      await api.sendDraft({ ...c.draft, html: render(c.draft.text) });
      setCompose(null);
      setComposeStatus("");
      clearFailure("send");
      setNote({ id: Date.now(), text: `Sent "${c.draft.subject || "(no subject)"}"` });
      qc.invalidateQueries({ queryKey: ["inbox"] });
      qc.invalidateQueries({ queryKey: ["thread"] });
    } catch (e) {
      setComposeStatus("Not sent");
      fail("send", `Couldn't send: ${e}. The draft is kept.`, { label: "Retry", run: () => void sendCompose(), tip: "Send again" });
    }
  }

  async function attach() {
    try {
      const files = await api.pickFiles();
      const c = composeRef.current;
      if (c && files.length) updateDraft({ attachments: [...c.draft.attachments, ...files.map((f) => ({ kind: "file" as const, ...f }))] });
    } catch (e) {
      fail("attach", `Couldn't attach: ${e}`);
    }
  }

  /** Opens the composer, saving one that's already open. */
  async function startCompose(draft: Draft, focus: Compose["focus"]) {
    if (composeRef.current) await closeCompose();
    if (composeRef.current) return; // its save failed: keep it
    setReading(false);
    setCompose({ draft, focus, anchor: latest.current.selected });
  }

  function composeNew() {
    const { mailbox, current, view } = latest.current;
    const account = mailbox?.account ?? current?.account ?? view?.accounts.find((a) => a.signedIn)?.email;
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
      else setNote({ id: Date.now(), text: "No draft found in this conversation" });
    } catch (e) {
      fail("draft-open", `Couldn't open the draft: ${e}`);
    }
  }

  // Moving to another conversation or mailbox closes the composer, saved.
  useEffect(() => {
    const c = composeRef.current;
    if (c && selected !== c.anchor) void closeCompose();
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

  /** Asks Gmail again for the list on screen, and the labels. */
  function refresh() {
    const { search, mailbox } = latest.current;
    if (search) void searchView.refetch();
    else if (mailbox?.account === null) void starredView.refetch();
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
      setNote({ id: Date.now(), text: `Images ${on ? "on" : "off"} for ${sender}` });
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
      setNote({ id: Date.now(), text: "No attachments in this conversation" });
      return;
    }
    setNote({ id: Date.now(), text: `Downloading ${all.length} ${all.length === 1 ? "file" : "files"}…` });
    api.downloadAttachments(c.account, all).then(
      (saved) => setNote({ id: Date.now(), text: `Saved ${saved.length === 1 ? saved[0] : `${saved.length} files`} to Downloads` }),
      (e) => fail("download", `Couldn't download the attachments: ${e}`),
    );
  }, [fail]);

  const reloadConfig = useCallback(async () => {
    const v = await api.reloadConfig();
    qc.setQueryData(["app"], v);
    qc.invalidateQueries({ queryKey: ["inbox"] });
    setNote({ id: Date.now(), text: v.error ? "Config has an error" : "Config reloaded" });
  }, [qc]);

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
        next: () => (inSidebar() ? sidebarKeys.current?.move(1) : latest.current.reading ? moveMessage(1) : move(1)),
        prev: () => (inSidebar() ? sidebarKeys.current?.move(-1) : latest.current.reading ? moveMessage(-1) : move(-1)),
        first: () => (inSidebar() ? sidebarKeys.current?.jump(0) : jump(0)),
        last: () => (inSidebar() ? sidebarKeys.current?.jump(-1) : jump(-1)),
        halfDown: () => (latest.current.reading ? scrollHalf(1) : move(HALF_PAGE)),
        halfUp: () => (latest.current.reading ? scrollHalf(-1) : move(-HALF_PAGE)),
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
          }
        },
        fold: (how) => (inSidebar() ? sidebarKeys.current?.fold(how) : foldMessage(how)),
        foldAll: (open) => (inSidebar() ? sidebarKeys.current?.foldAll(open) : foldMessages(open)),
        search: () => {
          setReading(false);
          searchRef.current?.focus();
          searchRef.current?.select();
        },
        allInboxes: () => setMailbox(null),
        allStarred: () => setMailbox(ALL_STARRED),
        accountInbox: (n) => {
          const a = latest.current.view?.accounts[n];
          if (a) setMailbox({ account: a.email });
        },
        goToLabel: () => openGoPicker(),
        scrollDown: () => scrollRef.current?.scrollBy?.({ top: SCROLL_STEP }),
        scrollUp: () => scrollRef.current?.scrollBy?.({ top: -SCROLL_STEP }),
        pageDown: () => scrollPage(1),
        pageUp: () => scrollPage(-1),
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
  function scrollHalf(d: number) {
    const el = scrollRef.current;
    if (el) el.scrollBy?.({ top: (d * el.clientHeight) / 2 });
  }
  /** A screen of the open message, keeping a little of the last one in view. */
  /** za / zo / zc on the selected message. */
  function foldMessage(how: "toggle" | "open" | "close") {
    const m = latest.current.conversation?.messages[latest.current.focusMsg];
    if (!m) return;
    setOpenMsgs((o) => {
      const n = new Set(o);
      const open = how === "toggle" ? !n.has(m.id) : how === "open";
      if (open) n.add(m.id);
      else n.delete(m.id);
      return n;
    });
  }
  /** zR / zM: every message of the conversation open, or folded. */
  function foldMessages(open: boolean) {
    const ms = latest.current.conversation?.messages ?? [];
    setOpenMsgs(new Set(open ? ms.map((m) => m.id) : []));
  }
  function inSidebar() {
    return latest.current.pane === "sidebar";
  }
  function scrollPage(d: number) {
    const el = scrollRef.current;
    if (el) el.scrollBy?.({ top: d * Math.max(SCROLL_STEP, el.clientHeight - PAGE_OVERLAP) });
  }
  function move(d: number) {
    const { threads, selected } = latest.current;
    if (threads.length === 0) return;
    const i = threads.findIndex((t) => key(t) === selected);
    setSelected(key(threads[Math.max(0, Math.min(threads.length - 1, i + d))]));
  }
  function jump(i: number) {
    const { threads, reading, conversation } = latest.current;
    if (reading) {
      const n = conversation?.messages.length ?? 0;
      if (n) setFocusMsg(i < 0 ? n - 1 : i);
      return;
    }
    if (threads.length) setSelected(key(threads.at(i)!));
  }
  function moveMessage(d: number) {
    const n = latest.current.conversation?.messages.length ?? 0;
    if (n) setFocusMsg((f) => Math.max(0, Math.min(n - 1, f + d)));
  }
  function toggleMessage(id: string) {
    setOpenMsgs((o) => {
      const n = new Set(o);
      if (n.has(id)) n.delete(id);
      else n.add(id);
      return n;
    });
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
  for (const p of allStarred && !search ? (starredView.data?.problems ?? []) : []) {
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
    : mailbox === null ? "All inboxes" : mailbox.account === null ? mailbox.label.name : mailbox.label ? `${mailbox.label.name} · ${mailboxName}` : `${mailboxName} inbox`;
  const marks = threads.filter((t) => marked.has(key(t))).length;
  const which = marks ? ` ${marks} marked` : "";

  // An empty inbox fills the stage (list and reader) with the skyline.
  const calm = !search && !mailbox?.label && !compose && !listLoading && threads.length === 0 && errors.length === 0;

  return (
    <div className="app">
      <Tooltip />
      <header className="titlebar" data-tauri-drag-region>
        <button className="newmail" data-tip="New mail (c)" onClick={composeNew}>
          <Icon name="pen" size={14} /> New mail
        </button>
        <span className="spacer" data-tauri-drag-region />
        <div className={`search${search ? " active" : ""}`}>
          <Icon name="search" size={14} />
          <input ref={searchRef} aria-label="Search mail" placeholder="Search mail ( / )" value={searchText}
            spellCheck={false}
            onChange={(e) => setSearchText(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter") {
                e.preventDefault();
                runSearch();
              } else if (e.key === "Escape") {
                e.preventDefault();
                e.stopPropagation();
                clearSearch();
              }
            }} />
          {search && (
            <button className="x" aria-label="Clear search" data-tip="Clear search (Esc)" onClick={clearSearch}>
              <Icon name="close" size={12} />
            </button>
          )}
        </div>
        <span className="spacer" data-tauri-drag-region />
        <button className="iconbtn" data-tip="Keyboard shortcuts (?)" aria-label="Keyboard shortcuts" onClick={() => setHelp(true)}>
          <Icon name="help" size={15} />
        </button>
        <button className="iconbtn" data-tip="Reload config (Cmd-r)" aria-label="Reload config" onClick={reloadConfig}>
          <Icon name="reload" size={15} />
        </button>
      </header>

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
              <Composer key={compose.draft.draftId ?? `${compose.anchor}:${compose.focus}`} draft={compose.draft}
                accounts={view.accounts.filter((a) => a.signedIn)} status={composeStatus} focus={compose.focus}
                onChange={updateDraft}
                onRemoveAttachment={(i) => updateDraft({ attachments: compose.draft.attachments.filter((_, j) => j !== i) })}
                actions={{ send: () => void sendCompose(), close: () => void closeCompose(), attach: () => void attach() }} />
            ) : (<>
            <div className="toolbar" role="toolbar" aria-label="Conversation actions">
              <button className="iconbtn" data-tip={`Archive${which} (a)`} aria-label="Archive" aria-disabled={!current}
                onClick={() => triage({ kind: "archive" })}>
                <Icon name="archive" color="var(--green)" />
              </button>
              <button className="iconbtn" data-tip={`Delete${which} (d)`} aria-label="Delete" aria-disabled={!current}
                onClick={() => triage({ kind: "trash" })}>
                <Icon name="trash" color="var(--red)" />
              </button>
              <button className="iconbtn" data-tip={`Move${which} to label (m)`} aria-label="Move to label" aria-disabled={!current}
                onClick={openMovePicker}>
                <Icon name="tag" color="var(--mauve)" />
              </button>
              <button className="iconbtn" data-tip={`${current?.starred ? "Unstar" : "Star"}${which} (s)`} aria-label="Star"
                aria-disabled={!current} aria-pressed={current?.starred ?? undefined} onClick={toggleStar}>
                <Icon name="star" color="var(--yellow)" fill={current?.starred ? "var(--yellow)" : "none"} />
              </button>
              <button className="iconbtn" data-tip={`Mark${which} ${current?.unread ? "read" : "unread"} (u)`} aria-label="Read or unread"
                aria-disabled={!current} onClick={toggleUnread}>
                <Icon name="unread" color="var(--blue)" />
              </button>
              <button className="iconbtn" data-tip="Undo (U)" aria-label="Undo" onClick={undo}>
                <Icon name="undo" color="var(--subtext1)" />
              </button>
              <span className="sep" />
              <button className="iconbtn" data-tip="Reply all (r)" aria-label="Reply all" aria-disabled={!conversation}
                onClick={() => composeReply()}>
                <Icon name="reply" color="var(--sky)" />
              </button>
              <button className="iconbtn" data-tip="Forward (f)" aria-label="Forward" aria-disabled={!conversation}
                onClick={() => composeReply(undefined, true)}>
                <Icon name="forward" color="var(--teal)" />
              </button>
              <span className="sep" />
              <button className="iconbtn" aria-label="Images for this sender" aria-disabled={!focusedSender}
                aria-pressed={focusedSender ? imagesAllowed.has(focusedSender) : undefined}
                data-tip={focusedSender
                  ? `Images ${imagesAllowed.has(focusedSender) ? "on" : "off"} for ${focusedSender}: turn ${imagesAllowed.has(focusedSender) ? "off" : "on"} (i)`
                  : "Images on/off for this sender (i)"}
                onClick={toggleImages}>
                <Icon name={focusedSender && imagesAllowed.has(focusedSender) ? "image" : "imageOff"} color="var(--peach)" />
              </button>
              <button className="iconbtn" data-tip="Download all attachments to Downloads (D)" aria-label="Download all attachments"
                aria-disabled={!conversation?.messages.some((m) => m.attachments.length)}
                onClick={() => conversation && downloadAll(conversation)}>
                <Icon name="download" color="var(--sky)" />
              </button>
              <button className="iconbtn" data-tip="Open in Gmail (B)" aria-label="Open in Gmail" aria-disabled={!current}
                onClick={openInGmail}>
                <Icon name="gmail" color="var(--lavender)" />
              </button>
            </div>
            {current ? (
              <Reader conversation={conversation} subject={current.subject}
                chip={currentAccount ? { text: `${currentAccount.group} · ${currentAccount.name}`, color: colors.get(currentAccount.group) } : null}
                open={openMsgs} focused={focusMsg} imagesAllowed={imagesAllowed} reading={reading}
                onToggle={toggleMessage}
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
      {picker && (
        <Picker<Label> title={picker.mode === "move" ? `Move to label in ${accounts.get(picker.account)?.name ?? picker.account}` : `Go to a label in ${accounts.get(picker.account)?.name ?? picker.account}`}
          items={picker.mode === "move" ? [INBOX_LABEL, ...(labels.get(picker.account) ?? [])] : labels.get(picker.account) ?? []} allowCreate={picker.mode === "move"} onPick={onPick} onClose={() => setPicker(null)} />
      )}
      {help && <CheatSheet labelKeys={labelKeys} onClose={() => setHelp(false)} />}
    </div>
  );
}
