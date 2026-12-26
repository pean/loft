// The composer: saved to Gmail Drafts on close, on leaving, and while idle.
import { useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { api, type Draft } from "./api";
import { isEmpty, render } from "./compose";
import type { Status } from "./useStatus";

/** Autosave to Drafts after this long without typing. */
const AUTOSAVE_MS = 5000;

export interface Compose {
  /** One per composer that opens: saving a draft must not make a new editor. */
  id: number;
  draft: Draft;
  focus: "to" | "body";
  /** The selection when it opened: moving away from it closes and saves. */
  anchor: string | null;
}

interface Options {
  status: Pick<Status, "notify" | "fail" | "clearFailure">;
  /** The selected conversation now, to anchor a new composer to. */
  selection: () => string | null;
  /** Keys leave the reader when a composer opens. */
  leaveReader: () => void;
}

export function useComposer({ status: { notify, fail, clearFailure }, selection, leaveReader }: Options) {
  const qc = useQueryClient();
  const [compose, setComposeState] = useState<Compose | null>(null);
  const [composeStatus, setComposeStatus] = useState("");
  const composeRef = useRef<Compose | null>(null);
  const setCompose = (c: Compose | null) => {
    composeRef.current = c;
    setComposeState(c);
  };
  const saving = useRef<Promise<unknown>>(Promise.resolve());
  const autosave = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const sending = useRef(false);
  const opened = useRef(0);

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
      notify("Saved to Drafts");
      qc.invalidateQueries({ queryKey: ["inbox"] });
    } catch (e) {
      setComposeStatus("");
      fail("draft", `Couldn't save the draft: ${e}`, { label: "Retry", run: () => void closeCompose(), tip: "Save to Drafts again" });
    }
  }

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
      notify(`Sent "${c.draft.subject || "(no subject)"}"`);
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
    leaveReader();
    setCompose({ id: ++opened.current, draft, focus, anchor: selection() });
  }

  /** Moving to another conversation or mailbox closes the composer, saved. */
  function closeUnlessAt(selected: string | null) {
    const c = composeRef.current;
    if (c && selected !== c.anchor) void closeCompose();
  }

  return { compose, composeStatus, updateDraft, closeCompose, sendCompose, attach, startCompose, closeUnlessAt };
}
