// The lines under the list: a note that fades, and failures that stay until fixed.
import { useCallback, useEffect, useState } from "react";
import type { ErrorLine, Note } from "./components/Status";

const NOTE_MS = 4000;

export function useStatus() {
  const [note, setNote] = useState<Note | null>(null);
  const [failures, setFailures] = useState<ErrorLine[]>([]);

  useEffect(() => {
    if (!note) return;
    const t = setTimeout(() => setNote(null), NOTE_MS);
    return () => clearTimeout(t);
  }, [note]);

  /** Shows a note; `undo` adds the hint that U takes it back. */
  const notify = useCallback((text: string, undo?: boolean) => setNote({ id: Date.now(), text, undo }), []);
  const fail = useCallback((id: string, text: string, action?: ErrorLine["action"]) => {
    setFailures((f) => [...f.filter((x) => x.id !== id), { id, text, action }]);
  }, []);
  const clearFailure = useCallback((id: string) => setFailures((f) => f.filter((x) => x.id !== id)), []);

  return { note, notify, failures, fail, clearFailure };
}

export type Status = ReturnType<typeof useStatus>;
