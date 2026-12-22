// The conversation on screen: loaded once the selection rests, with which of
// its messages are open and which one is selected, and scrolling the reader.
import { useEffect, useRef, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { api, type Conversation, type Thread } from "./api";

/** Wait before loading a conversation, so j/k through the list stays cheap. */
const SHOW_DELAY_MS = 150;
export const SCROLL_STEP = 60;
/** What Space and Ctrl-f leave of the last screen in view. */
const PAGE_OVERLAP = 60;

export function useConversation(current: Thread | null) {
  // Loaded again only when the thread changes (new message).
  const [shown, setShown] = useState<Thread | null>(null);
  useEffect(() => {
    const t = setTimeout(() => setShown(current), SHOW_DELAY_MS);
    return () => clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [current?.account, current?.id, current?.date, current?.count]);
  const query = useQuery({
    queryKey: ["thread", shown?.account, shown?.id, shown?.date, shown?.count],
    queryFn: () => api.thread(shown!),
    enabled: !!shown,
    staleTime: Infinity,
    retry: false,
  });
  const conversation: Conversation | null =
    current && query.data?.id === current.id && query.data.account === current.account ? query.data : null;

  const [open, setOpen] = useState<Set<string>>(new Set());
  const [focused, setFocused] = useState(0);
  const scrollRef = useRef<HTMLDivElement | null>(null);

  // A newly shown conversation opens its unread messages and the newest one.
  useEffect(() => {
    if (!conversation) return;
    const ms = conversation.messages;
    const unread = new Set(ms.filter((m) => m.unread).map((m) => m.id));
    if (ms.length) unread.add(ms[ms.length - 1].id);
    setOpen(unread);
    const firstUnread = ms.findIndex((m) => m.unread);
    setFocused(firstUnread >= 0 ? firstUnread : Math.max(0, ms.length - 1));
    scrollRef.current?.scrollTo?.({ top: 0 });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [conversation?.id, conversation?.account]);

  // The keys are bound once, so what they call reads the latest through this.
  const now = useRef({ conversation, focused });
  now.current = { conversation, focused };
  const count = () => now.current.conversation?.messages.length ?? 0;

  return {
    /** The thread being loaded, which may lag the selection by a moment. */
    shown,
    query,
    conversation,
    open,
    focused,
    setFocused,
    scrollRef,
    toggle: (id: string) =>
      setOpen((o) => {
        const n = new Set(o);
        if (n.has(id)) n.delete(id);
        else n.add(id);
        return n;
      }),
    /** za / zo / zc on the selected message. */
    fold: (how: "toggle" | "open" | "close") => {
      const m = now.current.conversation?.messages[now.current.focused];
      if (!m) return;
      setOpen((o) => {
        const n = new Set(o);
        const wanted = how === "toggle" ? !n.has(m.id) : how === "open";
        if (wanted) n.add(m.id);
        else n.delete(m.id);
        return n;
      });
    },
    /** zR / zM: every message of the conversation open, or folded. */
    foldAll: (all: boolean) => setOpen(new Set(all ? (now.current.conversation?.messages ?? []).map((m) => m.id) : [])),
    /** j / k in the reader. */
    move: (d: number) => {
      const n = count();
      if (n) setFocused((f) => Math.max(0, Math.min(n - 1, f + d)));
    },
    /** gg / G in the reader; -1 is the last message. */
    jump: (i: number) => {
      const n = count();
      if (n) setFocused(i < 0 ? n - 1 : i);
    },
    scrollBy: (top: number) => scrollRef.current?.scrollBy?.({ top }),
    scrollHalf: (d: number) => {
      const el = scrollRef.current;
      if (el) el.scrollBy?.({ top: (d * el.clientHeight) / 2 });
    },
    /** A screen of the open message, keeping a little of the last one in view. */
    scrollPage: (d: number) => {
      const el = scrollRef.current;
      if (el) el.scrollBy?.({ top: d * Math.max(SCROLL_STEP, el.clientHeight - PAGE_OVERLAP) });
    },
  };
}
