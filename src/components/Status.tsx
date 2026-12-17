// The bottom-of-list lines: a fading note after triage, and red errors that
// stay until fixed. Never a dialog.

export interface Note {
  id: number;
  text: string;
  /** Show "U to undo". */
  undo?: boolean;
}

export interface ErrorLine {
  id: string;
  text: string;
  action?: { label: string; run: () => void; tip?: string };
}

export function Status({ note, errors }: { note: Note | null; errors: ErrorLine[] }) {
  if (!note && errors.length === 0) return null;
  return (
    <div className="status">
      {errors.map((e) => (
        <div key={e.id} className="error" role="alert">
          <span className="msg">{e.text}</span>
          {e.action && <button onClick={e.action.run} data-tip={e.action.tip}>{e.action.label}</button>}
        </div>
      ))}
      {note && (
        <div key={note.id} className="fade" role="status">
          <span className="msg">{note.text}</span>
          {note.undo && <span className="muted"><span className="kbd">U</span> to undo</span>}
        </div>
      )}
    </div>
  );
}
