import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, type Account, type AppView, type Inbox, type Thread } from "./api";
import { groupColors } from "./format";
import { key, remove, restore, selectAfterRemove, visible } from "./inbox";
import { bindKeys } from "./keymap";
import { Icon } from "./components/Icon";
import { Sidebar, type Mailbox } from "./components/Sidebar";
import { ThreadList } from "./components/ThreadList";
import { Status, type ErrorLine, type Note } from "./components/Status";

const NOTE_MS = 4000;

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
  const latest = useRef({ threads, selected, archive, unarchive, reloadConfig });
  latest.current = { threads, selected, archive, unarchive, reloadConfig };
  useEffect(
    () =>
      bindKeys(window, {
        next: () => move(1),
        prev: () => move(-1),
        first: () => jump(0),
        last: () => jump(-1),
        archive: () => {
          const { threads, selected, archive } = latest.current;
          const t = threads.find((x) => key(x) === selected);
          if (t) archive.mutate(t);
        },
        undo: () => {
          const u = undoStack.current.pop();
          if (u) latest.current.unarchive.mutate(u);
        },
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
    const { threads } = latest.current;
    if (threads.length) setSelected(key(threads.at(i)!));
  }

  // Red lines: config errors, per-account fetch problems, failed actions.
  const errors: ErrorLine[] = [];
  if (inbox.error) errors.push({ id: "inbox", text: `Couldn't load the inbox: ${inbox.error}` });
  for (const p of inbox.data?.problems ?? []) {
    const name = accounts.get(p.account)?.name ?? p.account;
    errors.push({
      id: `problem:${p.account}`,
      text: `${name}: ${p.message}`,
      action: p.signIn ? { label: "Sign in", run: () => signIn(p.account) } : undefined,
    });
  }
  errors.push(...failures);

  if (!view) return <div className="app" />;

  const current = threads.find((t) => key(t) === selected) ?? null;
  const title = mailbox === null ? "All inboxes" : `${accounts.get(mailbox)?.name ?? mailbox}`;

  return (
    <div className="app">
      <header className="titlebar" data-tauri-drag-region>
        <span className="spacer" data-tauri-drag-region />
        <button className="iconbtn" title="Reload config (Cmd-r)" aria-label="Reload config" onClick={reloadConfig}>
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
          <ThreadList title={title} threads={threads} selected={selected} onSelect={setSelected}
            accounts={accounts} colors={colors} loading={anySignedIn && inbox.isLoading}>
            <Status note={note} errors={errors} />
          </ThreadList>
          <main className="pane">
            <div className="toolbar" role="toolbar" aria-label="Conversation actions">
              <button className="iconbtn" title="Archive (a)" aria-label="Archive" disabled={!current}
                onClick={() => current && archive.mutate(current)}>
                <Icon name="archive" color="var(--green)" />
              </button>
              <button className="iconbtn" title="Undo (U)" aria-label="Undo"
                onClick={() => {
                  const u = undoStack.current.pop();
                  if (u) unarchive.mutate(u);
                }}>
                <Icon name="undo" color="var(--subtext1)" />
              </button>
            </div>
            <div className="pane-body">
              {current ? (
                <>
                  <h2>{current.subject}</h2>
                  <p className="muted">{current.from}</p>
                  <p className="muted">The conversation view comes in the next slice.</p>
                </>
              ) : (
                <p className="muted">{anySignedIn ? "Nothing selected." : "Sign in to an account in the sidebar to see its inbox."}</p>
              )}
            </div>
          </main>
        </div>
      )}
    </div>
  );
}
