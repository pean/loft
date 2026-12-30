// The conversation, Gmail style: one card per message, older ones folded
// to a line, the selected one outlined.
import { useEffect, useMemo, useRef } from "react";
import type { Attachment, Conversation, Message } from "../api";
import { cleanUrl, fileSize, fixContrast, linkify, messageDate, openable, prepareMail } from "../mail";
import { Icon } from "./Icon";

export function Reader({ conversation, subject, chip, open, focused, imagesAllowed, reading, onToggle, onFocus,
  onOpenLink, onOpenAttachment, onDownloadAll, hasDraft, onContinueDraft, onReply, onForward, scrollRef }: {
  conversation: Conversation | null;
  /** Shown while the conversation loads. */
  subject: string;
  chip: { text: string; color?: string } | null;
  open: Set<string>;
  focused: number;
  imagesAllowed: Set<string>;
  /** Keys go to the reader (l or Enter), not the list. */
  reading: boolean;
  onToggle: (id: string) => void;
  onFocus: (i: number) => void;
  onOpenLink: (url: string) => void;
  onOpenAttachment: (a: Attachment) => void;
  onDownloadAll: () => void;
  hasDraft: boolean;
  onContinueDraft: () => void;
  onReply: (i: number) => void;
  onForward: (i: number) => void;
  scrollRef: React.RefObject<HTMLDivElement | null>;
}) {
  const focusedRef = useRef<HTMLElement | null>(null);
  useEffect(() => {
    focusedRef.current?.scrollIntoView?.({ block: "nearest" });
  }, [focused, conversation?.id]);

  return (
    <div className="pane-body" ref={scrollRef}>
      <div className="reader">
        <div className="reader-head">
          <h2>{conversation?.subject ?? subject}</h2>
          {hasDraft && (
            <button className="draftbtn" onClick={onContinueDraft} data-tip="Open the saved draft in the composer">
              <Icon name="pen" size={13} /> Continue draft
            </button>
          )}
          {chip && <span className="chip big" style={{ color: chip.color }}>{chip.text}</span>}
        </div>
        {!conversation ? (
          <p className="muted">Loading…</p>
        ) : (
          conversation.messages.map((m, i) => {
            const isOpen = open.has(m.id);
            const isFocused = i === focused;
            return (
              <article key={m.id} ref={isFocused ? focusedRef : undefined}
                className={`message${isFocused && reading ? " focused" : ""}`} onMouseDown={() => onFocus(i)}>
                <button className="message-head" aria-expanded={isOpen} onClick={() => onToggle(m.id)}
                  data-tip={isOpen ? "Collapse (Enter)" : "Expand (Enter)"}>
                  <span className="avatar" aria-hidden="true">{m.from[0]?.toUpperCase()}</span>
                  <span className="who">
                    <span className={`name${m.unread ? " unread" : ""}`}>{m.from}</span>
                    {isOpen ? (
                      <span className="to">to {[m.to, m.cc].filter(Boolean).join(", ") || "undisclosed recipients"}</span>
                    ) : (
                      <span className="snip">{m.snippet}</span>
                    )}
                  </span>
                  {m.attachments.length > 0 && <Icon name="clip" size={13} color="var(--subtext0)" />}
                  <span className="when">{messageDate(m.date)}</span>
                </button>
                {m.authWarning && (
                  <div className="auth-warning" role="note">
                    <Icon name="alert" size={14} />
                    <span>{m.authWarning} Be careful with links, attachments and requests for money or passwords.</span>
                  </div>
                )}
                {isOpen && (
                  <>
                    <Body message={m} imagesOn={imagesAllowed.has(m.fromEmail)} onOpenLink={onOpenLink} onClickInside={() => onFocus(i)} />
                    {m.attachments.length > 0 && (
                      <div className="files">
                        {m.attachments.map((a) => (
                          <button key={a.attachmentId} className="file" onClick={() => onOpenAttachment(a)}
                            data-tip={`Open ${a.filename}${isFocused ? " (O opens all)" : ""}`}>
                            <Icon name="file" size={14} color="var(--subtext1)" />
                            <span>{a.filename}</span>
                            <span className="muted">{fileSize(a.size)}</span>
                          </button>
                        ))}
                        <button className="file linkish" onClick={onDownloadAll} data-tip="Save every attachment in the conversation to Downloads (D)">
                          <Icon name="download" size={14} color="var(--sky)" />
                          Download all
                        </button>
                      </div>
                    )}
                    <div className="msg-actions">
                      <button onClick={() => onReply(i)} data-tip="Reply to everyone on From and Cc (r)">Reply all</button>
                      <button onClick={() => onForward(i)} data-tip="Forward (f)">Forward</button>
                    </div>
                  </>
                )}
              </article>
            );
          })
        )}
      </div>
    </div>
  );
}

function Body({ message, imagesOn, onOpenLink, onClickInside }: {
  message: Message;
  imagesOn: boolean;
  onOpenLink: (url: string) => void;
  /** A click in an HTML mail, which the card around it doesn't see. */
  onClickInside: () => void;
}) {
  if (message.html) return <HtmlBody html={message.html} imagesOn={imagesOn} onOpenLink={onOpenLink} onClickInside={onClickInside} />;
  const text = message.text ?? message.snippet;
  const pieces = linkify(text);
  const trackers = pieces.filter((p) => "link" in p && cleanUrl(p.link) !== p.link).length;
  return (
    <>
      <div className="plain">
        {pieces.map((p, i) =>
          "link" in p ? (
            <a key={i} href={p.link} data-tip={cleanUrl(p.link)} onClick={(e) => { e.preventDefault(); onOpenLink(p.link); }}>{p.link}</a>
          ) : (
            <span key={i}>{p.text}</span>
          ),
        )}
      </div>
      <Blocked count={trackers} />
    </>
  );
}

/** A quiet note of what loft kept out of the mail. */
function Blocked({ count }: { count: number }) {
  if (!count) return null;
  return <div className="blocked">Blocked {count} {count === 1 ? "tracker" : "trackers"}</div>;
}

/** How often to look whether a clicked mail can give the keys back. */
const KEYS_BACK_MS = 200;

/**
 * A click in the mail moves the keyboard into its frame. WebKit runs no
 * listeners in a frame without scripts, not even ours, so every key would go
 * dead there. This takes the keyboard back, unless text is selected: then the
 * frame keeps it, or Cmd-c would have nothing to copy.
 */
function useKeysBack(frame: React.RefObject<HTMLIFrameElement | null>, onClickInside: () => void) {
  const clicked = useRef(onClickInside);
  clicked.current = onClickInside;
  useEffect(() => {
    let timer: ReturnType<typeof setInterval> | undefined;
    const stop = () => clearInterval(timer);
    const inside = () => !!frame.current && document.activeElement === frame.current;
    const onBlur = () => {
      // set only once the focus has moved
      setTimeout(() => {
        if (!inside()) return;
        clicked.current();
        stop();
        timer = setInterval(() => {
          if (!inside()) return stop();
          if (frame.current?.contentDocument?.getSelection()?.toString()) return;
          stop();
          frame.current?.blur();
          window.focus();
        }, KEYS_BACK_MS);
      });
    };
    window.addEventListener("blur", onBlur);
    return () => {
      stop();
      window.removeEventListener("blur", onBlur);
    };
  }, [frame]);
}

/** Sanitised HTML in a script-free iframe, grown to its content's height. */
function HtmlBody({ html, imagesOn, onOpenLink, onClickInside }: {
  html: string;
  imagesOn: boolean;
  onOpenLink: (url: string) => void;
  onClickInside: () => void;
}) {
  const frame = useRef<HTMLIFrameElement | null>(null);
  useKeysBack(frame, onClickInside);
  const { doc, trackers } = useMemo(() => prepareMail(html, imagesOn), [html, imagesOn]);
  const linkRef = useRef(onOpenLink);
  linkRef.current = onOpenLink;

  const cleanup = useRef<(() => void) | null>(null);
  const handled = useRef<Document | null>(null);
  useEffect(() => () => cleanup.current?.(), []);
  // The frame may have loaded before React's handler ran: set up what a load would.
  useEffect(() => {
    const d = frame.current?.contentDocument;
    if (d?.readyState === "complete" && d.body?.childNodes.length) onLoadRef.current();
  }, [doc]);

  // React attaches onLoad before the document loads, so it can't be missed
  // (an effect-added listener could be, and the mail would stay folded to its
  // starting height with links navigating inside the frame).
  const onLoadRef = useRef<() => void>(() => {});
  const onLoad = () => {
    const f = frame.current;
    const d = f?.contentDocument;
    if (!f || !d || handled.current === d) return;
    handled.current = d;
    cleanup.current?.();
    fixContrast(d, imagesOn);
    const fit = () => {
      // Mail wider than the frame is shrunk to fit as a whole, like on Android.
      const root = d.documentElement;
      root.style.zoom = "";
      if (root.scrollWidth > root.clientWidth && root.clientWidth > 0) root.style.zoom = String(root.clientWidth / root.scrollWidth);
      f.style.height = `${d.documentElement.scrollHeight}px`;
    };
    fit();
    let observer: ResizeObserver | undefined;
    if (typeof ResizeObserver !== "undefined") {
      observer = new ResizeObserver(fit);
      observer.observe(d.documentElement);
    }
    cleanup.current = () => observer?.disconnect();
    // Links open in the browser; nothing navigates inside loft.
    d.addEventListener("click", (e) => {
      const a = (e.target as Element | null)?.closest?.("a, area");
      if (!a) return;
      e.preventDefault();
      e.stopPropagation();
      const href = a.getAttribute("href");
      if (openable(href)) linkRef.current(href.trim());
    }, true);
  };

  onLoadRef.current = onLoad;

  // allow-same-origin without allow-scripts: loft can measure and listen to
  // the document, the mail itself can run nothing.
  return (
    <>
      <iframe ref={frame} className="html" title="Message" sandbox="allow-same-origin" srcDoc={doc} onLoad={onLoad} />
      <Blocked count={trackers} />
    </>
  );
}
