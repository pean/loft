// The composer, in the right pane: From/To/Cc/Subject, a CodeMirror
// Markdown editor with vim keys, and a Preview of what will be sent.
// Cmd-Enter sends, Cmd-p previews, Cmd-Shift-a attaches, Cmd-w closes and
// saves to Drafts. No dialogs.
import { useEffect, useRef, useState } from "react";
import { Decoration, EditorView, ViewPlugin, keymap, type DecorationSet, type ViewUpdate } from "@codemirror/view";
import { syntaxTree } from "@codemirror/language";
import { EditorState } from "@codemirror/state";
import { markdown } from "@codemirror/lang-markdown";
import { defaultKeymap, history, historyKeymap } from "@codemirror/commands";
import { vim } from "@replit/codemirror-vim";
import type { Account, Draft } from "../api";
import { fileSize } from "../mail";
import { render } from "../compose";
import { Icon } from "./Icon";

const codeLine = Decoration.line({ class: "cm-codeblock" });

/** Lines of a fenced or indented code block, so a block reads as one block, not as lines of text. */
const codeBlocks = ViewPlugin.fromClass(
  class {
    decorations: DecorationSet;
    constructor(view: EditorView) {
      this.decorations = build(view);
    }
    update(u: ViewUpdate) {
      if (u.docChanged || u.viewportChanged) this.decorations = build(u.view);
    }
  },
  { decorations: (v) => v.decorations },
);

function build(view: EditorView): DecorationSet {
  const lines: number[] = [];
  for (const { from, to } of view.visibleRanges) {
    syntaxTree(view.state).iterate({
      from,
      to,
      enter: (n) => {
        if (n.name !== "FencedCode" && n.name !== "CodeBlock") return;
        const first = view.state.doc.lineAt(n.from).number;
        const last = view.state.doc.lineAt(n.to).number;
        for (let i = first; i <= last; i++) lines.push(i);
        return false;
      },
    });
  }
  const unique = [...new Set(lines)].sort((a, b) => a - b);
  return Decoration.set(unique.map((i) => codeLine.range(view.state.doc.line(i).from)));
}

const theme = EditorView.theme(
  {
    "&": { color: "var(--text)", backgroundColor: "transparent", height: "100%", fontSize: "14px" },
    ".cm-content": { fontFamily: "ui-monospace, SFMono-Regular, Menlo, monospace", caretColor: "var(--rosewater)", padding: "16px 0" },
    ".cm-line": { padding: "0 20px", lineHeight: "1.6" },
    "&.cm-focused": { outline: "none" },
    ".cm-cursor, .cm-fat-cursor": { borderLeftColor: "var(--rosewater)" },
    "&:not(.cm-focused) .cm-fat-cursor": { outline: "1px solid var(--overlay1)", background: "transparent" },
    ".cm-fat-cursor": { background: "var(--rosewater) !important", color: "var(--base) !important" },
    ".cm-selectionBackground, &.cm-focused .cm-selectionBackground": { backgroundColor: "var(--surface1) !important" },
    ".cm-panels": { backgroundColor: "var(--mantle)", color: "var(--subtext0)" },
    ".cm-codeblock": { backgroundColor: "var(--surface0)" },
    ".cm-vim-panel": { padding: "2px 20px", fontFamily: "ui-monospace, monospace" },
  },
  { dark: true },
);

export interface ComposerActions {
  send: () => void;
  close: () => void;
  attach: () => void;
}

export function Composer({ draft, accounts, status, focus, onChange, onRemoveAttachment, actions }: {
  draft: Draft;
  /** Signed-in accounts, for From. */
  accounts: Account[];
  /** "Saving…", "Saved", "Sending…" */
  status: string;
  /** Where the cursor starts. */
  focus: "to" | "body";
  onChange: (d: Partial<Draft>) => void;
  onRemoveAttachment: (i: number) => void;
  actions: ComposerActions;
}) {
  const [preview, setPreview] = useState(false);
  const host = useRef<HTMLDivElement | null>(null);
  const view = useRef<EditorView | null>(null);
  const toRef = useRef<HTMLInputElement | null>(null);
  const latest = useRef({ onChange, actions });
  latest.current = { onChange, actions };

  // The editor is made once per composer; its text flows out through onChange.
  useEffect(() => {
    if (!host.current) return;
    const v = new EditorView({
      parent: host.current,
      state: EditorState.create({
        doc: draft.text,
        extensions: [
          vim(),
          // Cmd-Enter, -w, -p and -Shift-a are caught before the editor sees
          // them (onKeyDownCapture below), so they work in every field and
          // run once.
          keymap.of([
            ...historyKeymap,
            ...defaultKeymap,
          ]),
          history(),
          markdown(),
          codeBlocks,
          EditorView.lineWrapping,
          theme,
          EditorView.updateListener.of((u) => {
            if (u.docChanged) latest.current.onChange({ text: u.state.doc.toString() });
          }),
        ],
      }),
    });
    view.current = v;
    if (focus === "body") {
      v.focus();
      v.dispatch({ selection: { anchor: 0 } });
    } else {
      toRef.current?.focus();
    }
    return () => v.destroy();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const previewRef = useRef<HTMLDivElement | null>(null);
  const togglePreview = () => setPreview((p) => !p);
  // Keep the keyboard in the composer: the hidden editor can't hold focus.
  useEffect(() => {
    if (preview) previewRef.current?.focus();
    else if (view.current && document.activeElement === document.body) view.current.focus();
  }, [preview]);

  // The composer's Cmd keys, from any field and the editor.
  const onKeyDown = (e: React.KeyboardEvent) => {
    if (!e.metaKey) return;
    const k = e.key.toLowerCase();
    const run = (f: () => void) => {
      e.preventDefault();
      e.stopPropagation();
      f();
    };
    if (k === "enter") run(actions.send);
    else if (k === "w") run(actions.close);
    else if (k === "p") run(togglePreview);
    else if (k === "a" && e.shiftKey) run(actions.attach);
  };

  return (
    <div className="composer" onKeyDownCapture={onKeyDown}>
      <div className="toolbar" role="toolbar" aria-label="Composer actions">
        <button className="send" onClick={actions.send} data-tip="Send (Cmd-Enter)">
          <Icon name="send" size={14} /> Send
        </button>
        <button className="iconbtn" onClick={actions.attach} aria-label="Attach files" data-tip="Attach files (Cmd-Shift-a)">
          <Icon name="clip" color="var(--sky)" />
        </button>
        <div className="segmented" role="group" aria-label="View">
          <button aria-pressed={!preview} onClick={() => setPreview(false)} data-tip="Markdown (Cmd-p)">Markdown</button>
          <button aria-pressed={preview} onClick={() => setPreview(true)} data-tip="Preview (Cmd-p)">Preview</button>
        </div>
        <span className="spacer" />
        <span className="muted">{status}</span>
        <button className="iconbtn" onClick={actions.close} aria-label="Close composer" data-tip="Close; saves to Drafts (Cmd-w)">
          <Icon name="close" color="var(--subtext1)" />
        </button>
      </div>
      <div className="fields">
        <label>
          <span>From</span>
          <select value={draft.account} onChange={(e) => onChange({ account: e.target.value })}
            disabled={!!draft.threadId} data-tip={draft.threadId ? "A reply goes from the conversation's account" : "Send from"}>
            {accounts.map((a) => <option key={a.email} value={a.email}>{a.name} · {a.email}</option>)}
          </select>
        </label>
        <label>
          <span>To</span>
          <input ref={toRef} value={draft.to} onChange={(e) => onChange({ to: e.target.value })} spellCheck={false} />
        </label>
        <label>
          <span>Cc</span>
          <input value={draft.cc} onChange={(e) => onChange({ cc: e.target.value })} spellCheck={false} />
        </label>
        <label>
          <span>Subject</span>
          <input value={draft.subject} onChange={(e) => onChange({ subject: e.target.value })} />
        </label>
      </div>
      {draft.attachments.length > 0 && (
        <div className="files compose-files">
          {draft.attachments.map((a, i) => (
            <span key={`${a.kind}:${a.kind === "file" ? a.path : a.attachmentId}`} className="file">
              <Icon name="file" size={14} color="var(--subtext1)" />
              <span>{a.kind === "file" ? a.name : a.filename}</span>
              <span className="muted">{fileSize(a.size)}</span>
              <button className="x" aria-label={`Remove ${a.kind === "file" ? a.name : a.filename}`} data-tip="Remove"
                onClick={() => onRemoveAttachment(i)}>×</button>
            </span>
          ))}
        </div>
      )}
      <div className="editor" ref={host} hidden={preview} />
      {preview && (
        <div className="preview" ref={previewRef} tabIndex={-1} dangerouslySetInnerHTML={{ __html: render(draft.text) }} />
      )}
    </div>
  );
}
