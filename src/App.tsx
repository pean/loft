import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, type Account, type AppView, type Attachment, type Conversation, type Inbox, type Thread } from "./api";
import { groupColors } from "./format";
import { key, remove, restore, selectAfterRemove, visible } from "./inbox";
import { bindKeys } from "./keymap";
import { Icon } from "./components/Icon";
import { Sidebar, type Mailbox } from "./components/Sidebar";
import { ThreadList } from "./components/ThreadList";
import { Status, type ErrorLine, type Note } from "./components/Status";
import { Reader } from "./components/Reader";
import { Tooltip } from "./components/Tooltip";

const NOTE_MS = 4000;
/** Wait before loading a conversation, so j/k through the list stays cheap. */
const SHOW_DELAY_MS = 150;
/** Like Gmail: a conversation on screen this long counts as read. */
const READ_AFTER_MS = 3000;
const SCROLL_STEP = 60;

interface Undo {
  thread: Thread;
  index: number;
}

export function App() {
  const qc = useQueryClient();
  const app = useQuery({ queryKey: ["app"], queryFn: api.appState });
  const view: AppView | undefined = app.data;
  const anySignedIn = !!view?.accounts.some((a) => a.signedIn);
  const inbox = useQuery({
    queryKey: ["inbox"],
    queryFn: api.inbox,
    enabled: anySignedIn,
    // the next poll is the retry: an instant one only spends Gmail quota
    retry: false,
    refetchInterval: (view?.pollSeconds ?? 60) * 1000,
  });

  const [mailbox, setMailbox] = useState<Mailbox>(null);
  const [selected, setSelected] = useState<string | null>(null);
  const [note, setNote] = useState<Note | null>(null);
  const [failures, setFailures] = useState<ErrorLine[]>([]);
  const [signingIn, setSigningIn] = useState<string | null>(null);
  const undoStack = useRef<Undo[]>([]);
  // Reader: whether keys drive the conversation, which messages are open,
  // and which one is selected.
  const [reading, setReading] = useState(false);
  const [openMsgs, setOpenMsgs] = useState<Set<string>>(new Set());
  const [focusMsg, setFocusMsg] = useState(0);
  const scrollRef = useRef<HTMLDivElement | null>(null);

  const accounts = useMemo(() => new Map((view?.accounts ?? []).map((a) => [a.email, a] as [string, Account])), [view]);
  const colors = useMemo(() => groupColors((view?.accounts ?? []).map((a) => a.group)), [view]);
  const all = inbox.data?.threads ?? [];
  const threads = visible(all, mailbox);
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

  const imagesQuery = useQuery({ queryKey: ["imagesOff"], queryFn: api.imagesOff, staleTime: Infinity });
  const imagesOff = useMemo(() => new Set(imagesQuery.data ?? []), [imagesQuery.data]);

  useEffect(() => {
    if (!note) return;
    const t = setTimeout(() => setNote(null), NOTE_MS);
    return () => clearTimeout(t);
  }, [note]);

  const fail = useCallback((id: string, text: string, action?: ErrorLine["action"]) => {
    setFailures((f) => [...f.filter((x) => x.id !== id), { id, text, action }]);
  }, []);
  const clearFailure = (id: string) => setFailures((f) => f.filter((x) => x.id !== id));

  const setThreads = (f: (list: Thread[]) => Thread[]) =>
    qc.setQueryData<Inbox>(["inbox"], (old) => (old ? { ...old, threads: f(old.threads) } : old));

  const archive = useMutation({
    mutationFn: (t: Thread) => api.archive(t),
    onMutate: async (t) => {
      await qc.cancelQueries({ queryKey: ["inbox"] });
      const shown = visible(qc.getQueryData<Inbox>(["inbox"])?.threads ?? [], mailbox);
      const shownIndex = shown.findIndex((x) => key(x) === key(t));
      let index = -1;
      setThreads((list) => {
        const r = remove(list, t);
        index = r.index;
        return r.list;
      });
      undoStack.current.push({ thread: t, index });
      setSelected(selectAfterRemove(shown.filter((x) => key(x) !== key(t)), shownIndex));
      setNote({ id: Date.now(), text: `Archived "${t.subject}"`, undo: true });
      return { index };
    },
    onError: (e, t, ctx) => {
      if (ctx) setThreads((list) => restore(list, t, ctx.index));
      undoStack.current = undoStack.current.filter((u) => key(u.thread) !== key(t));
      fail(`archive:${key(t)}`, `Couldn't archive "${t.subject}": ${e}`);
    },
  });

  const unarchive = useMutation({
    mutationFn: (u: Undo) => api.unarchive(u.thread),
    onMutate: async (u) => {
      await qc.cancelQueries({ queryKey: ["inbox"] });
      setThreads((list) => restore(list, u.thread, u.index));
      setSelected(key(u.thread));
      setNote({ id: Date.now(), text: `Back in the inbox: "${u.thread.subject}"` });
    },
    onError: (e, u) => {
      setThreads((list) => remove(list, u.thread).list);
      fail(`undo:${key(u.thread)}`, `Couldn't undo: ${e}`);
    },
  });

  const markRead = useMutation({
    mutationFn: (t: Thread) => api.markRead(t),
    onMutate: (t) => setThreads((list) => list.map((x) => (key(x) === key(t) ? { ...x, unread: false } : x))),
    onError: (e, t) => {
      setThreads((list) => list.map((x) => (key(x) === key(t) ? { ...x, unread: true } : x)));
      fail(`read:${key(t)}`, `Couldn't mark "${t.subject}" read: ${e}`);
    },
  });
  // Read after a few seconds on screen, or at once when opened with Enter.
  useEffect(() => {
    if (!current?.unread || !conversation) return;
    if (reading) {
      markRead.mutate(current);
      return;
    }
    const t = setTimeout(() => markRead.mutate(current), READ_AFTER_MS);
    return () => clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [current?.account, current?.id, current?.unread, conversation, reading]);

  const setImages = useMutation({
    mutationFn: ({ sender, on }: { sender: string; on: boolean }) => api.setImages(sender, on),
    onSuccess: (off, { sender, on }) => {
      qc.setQueryData(["imagesOff"], off);
      setNote({ id: Date.now(), text: `Images ${on ? "on" : "off"} for ${sender}` });
    },
    onError: (e) => fail("images", `Couldn't save the images choice: ${e}`),
  });

  const openLink = useCallback((url: string) => {
    api.openLink(url).catch((e) => fail("link", `Couldn't open the link: ${e}`));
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

  // Keys see the latest state through a ref, so they are bound once.
  const latest = useRef({ threads, selected, current, conversation, reading, focusMsg, imagesOff, archive, unarchive,
    reloadConfig, setImages, openAttachment, downloadAll });
  latest.current = { threads, selected, current, conversation, reading, focusMsg, imagesOff, archive, unarchive,
    reloadConfig, setImages, openAttachment, downloadAll };
  useEffect(
    () =>
      bindKeys(window, {
        next: () => (latest.current.reading ? moveMessage(1) : move(1)),
        prev: () => (latest.current.reading ? moveMessage(-1) : move(-1)),
        first: () => jump(0),
        last: () => jump(-1),
        open: () => {
          if (latest.current.current) setReading(true);
        },
        back: () => setReading(false),
        toggleMessage: () => {
          const m = latest.current.conversation?.messages[latest.current.focusMsg];
          if (m) toggleMessage(m.id);
        },
        scrollDown: () => scrollRef.current?.scrollBy?.({ top: SCROLL_STEP }),
        scrollUp: () => scrollRef.current?.scrollBy?.({ top: -SCROLL_STEP }),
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
        archive: () => {
          const { current, archive } = latest.current;
          if (current) archive.mutate(current);
        },
        undo: () => undo(),
        reloadConfig: () => latest.current.reloadConfig(),
      }),
    [],
  );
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
  /** Images on/off for the sender of the selected message, remembered. */
  function toggleImages() {
    const { conversation, focusMsg, imagesOff, setImages } = latest.current;
    const m = conversation?.messages[focusMsg];
    if (!m?.fromEmail) return;
    setImages.mutate({ sender: m.fromEmail, on: imagesOff.has(m.fromEmail) });
  }
  function openInGmail() {
    const t = latest.current.current;
    if (t) api.openInGmail(t).catch((e) => fail("gmail", `Couldn't open Gmail: ${e}`));
  }
  function undo() {
    const u = undoStack.current.pop();
    if (u) latest.current.unarchive.mutate(u);
  }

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
  if (conversationQuery.error && shown && current && key(shown) === key(current)) {
    errors.push({ id: "thread", text: `Couldn't load "${current.subject}": ${conversationQuery.error}`,
      action: { label: "Retry", run: () => conversationQuery.refetch(), tip: "Load the conversation again" } });
  }
  errors.push(...failures);

  if (!view) return <div className="app" />;

  const currentAccount = current ? accounts.get(current.account) : undefined;
  const focusedSender = conversation?.messages[focusMsg]?.fromEmail || null;
  const title = mailbox === null ? "All inboxes" : `${accounts.get(mailbox)?.name ?? mailbox}`;

  return (
    <div className="app">
      <Tooltip />
      <header className="titlebar" data-tauri-drag-region>
        <span className="spacer" data-tauri-drag-region />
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
          <Sidebar accounts={view.accounts} colors={colors} counts={counts} total={all.length} mailbox={mailbox}
            onSelect={setMailbox} onSignIn={signIn} signingIn={signingIn} />
          <ThreadList title={title} threads={threads} selected={selected}
            onSelect={(k) => { setSelected(k); setReading(false); }}
            accounts={accounts} colors={colors} loading={anySignedIn && inbox.isLoading}>
            <Status note={note} errors={errors} />
          </ThreadList>
          <main className="pane">
            <div className="toolbar" role="toolbar" aria-label="Conversation actions">
              <button className="iconbtn" data-tip="Archive (a)" aria-label="Archive" aria-disabled={!current}
                onClick={() => current && archive.mutate(current)}>
                <Icon name="archive" color="var(--green)" />
              </button>
              <button className="iconbtn" data-tip="Undo (U)" aria-label="Undo" onClick={undo}>
                <Icon name="undo" color="var(--subtext1)" />
              </button>
              <span className="sep" />
              <button className="iconbtn" aria-label="Images for this sender" aria-disabled={!focusedSender}
                aria-pressed={focusedSender ? imagesOff.has(focusedSender) : undefined}
                data-tip={focusedSender
                  ? `Images ${imagesOff.has(focusedSender) ? "off" : "on"} for ${focusedSender}: turn ${imagesOff.has(focusedSender) ? "on" : "off"} (i)`
                  : "Images on/off for this sender (i)"}
                onClick={toggleImages}>
                <Icon name={focusedSender && imagesOff.has(focusedSender) ? "imageOff" : "image"} color="var(--peach)" />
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
                open={openMsgs} focused={focusMsg} imagesOff={imagesOff} reading={reading}
                onToggle={toggleMessage}
                onFocus={(i) => { setFocusMsg(i); setReading(true); }}
                onOpenLink={openLink}
                onOpenAttachment={(a) => openAttachment(current.account, a)}
                onDownloadAll={() => conversation && downloadAll(conversation)}
                scrollRef={scrollRef} />
            ) : (
              <div className="pane-body">
                <p className="muted">{anySignedIn ? "Nothing selected." : "Sign in to an account in the sidebar to see its inbox."}</p>
              </div>
            )}
          </main>
        </div>
      )}
    </div>
  );
}
