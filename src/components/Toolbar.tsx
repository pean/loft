import type { Conversation, Thread } from "../api";
import { Icon } from "./Icon";

interface Props {
  current: Thread | null;
  conversation: Conversation | null;
  /** " 3 marked", or empty: what the triage buttons act on. */
  which: string;
  /** The sender of the selected message, for the images button. */
  sender: string | null;
  imagesAllowed: Set<string>;
  onArchive: () => void;
  onTrash: () => void;
  onMove: () => void;
  onStar: () => void;
  onSnooze: () => void;
  onUnread: () => void;
  onUndo: () => void;
  onReply: () => void;
  onForward: () => void;
  onImages: () => void;
  onDownloadAll: () => void;
  onOpenInGmail: () => void;
}

/** The buttons above the reader: triage, reply, images, attachments, Gmail. */
export function Toolbar({ current, conversation, which, sender, imagesAllowed, ...on }: Props) {
  const imagesOn = sender ? imagesAllowed.has(sender) : false;
  return (
    <div className="toolbar" role="toolbar" aria-label="Conversation actions">
      <button className="iconbtn" data-tip={`Archive${which} (a)`} aria-label="Archive" aria-disabled={!current}
        onClick={on.onArchive}>
        <Icon name="archive" color="var(--green)" />
      </button>
      <button className="iconbtn" data-tip={`Delete${which} (d)`} aria-label="Delete" aria-disabled={!current}
        onClick={on.onTrash}>
        <Icon name="trash" color="var(--red)" />
      </button>
      <button className="iconbtn" data-tip={`Move${which} to label (m)`} aria-label="Move to label" aria-disabled={!current}
        onClick={on.onMove}>
        <Icon name="tag" color="var(--mauve)" />
      </button>
      <button className="iconbtn" data-tip={`${current?.starred ? "Unstar" : "Star"}${which} (s)`} aria-label="Star"
        aria-disabled={!current} aria-pressed={current?.starred ?? undefined} onClick={on.onStar}>
        <Icon name="star" color="var(--yellow)" fill={current?.starred ? "var(--yellow)" : "none"} />
      </button>
      <button className="iconbtn" data-tip={`Snooze${which} (z)`} aria-label="Snooze" aria-disabled={!current}
        onClick={on.onSnooze}>
        <Icon name="clock" color="var(--sky)" />
      </button>
      <button className="iconbtn" data-tip={`Mark${which} ${current?.unread ? "read" : "unread"} (u)`} aria-label="Read or unread"
        aria-disabled={!current} onClick={on.onUnread}>
        <Icon name="unread" color="var(--blue)" />
      </button>
      <button className="iconbtn" data-tip="Undo (U)" aria-label="Undo" onClick={on.onUndo}>
        <Icon name="undo" color="var(--subtext1)" />
      </button>
      <span className="sep" />
      <button className="iconbtn" data-tip="Reply all (r)" aria-label="Reply all" aria-disabled={!conversation}
        onClick={on.onReply}>
        <Icon name="reply" color="var(--sky)" />
      </button>
      <button className="iconbtn" data-tip="Forward (f)" aria-label="Forward" aria-disabled={!conversation}
        onClick={on.onForward}>
        <Icon name="forward" color="var(--teal)" />
      </button>
      <span className="sep" />
      <button className="iconbtn" aria-label="Images for this sender" aria-disabled={!sender}
        aria-pressed={sender ? imagesOn : undefined}
        data-tip={sender
          ? `Images ${imagesOn ? "on" : "off"} for ${sender}: turn ${imagesOn ? "off" : "on"} (i)`
          : "Images on/off for this sender (i)"}
        onClick={on.onImages}>
        <Icon name={imagesOn ? "image" : "imageOff"} color="var(--peach)" />
      </button>
      <button className="iconbtn" data-tip="Download all attachments to Downloads (D)" aria-label="Download all attachments"
        aria-disabled={!conversation?.messages.some((m) => m.attachments.length)}
        onClick={on.onDownloadAll}>
        <Icon name="download" color="var(--sky)" />
      </button>
      <button className="iconbtn" data-tip="Open in Gmail (B)" aria-label="Open in Gmail" aria-disabled={!current}
        onClick={on.onOpenInGmail}>
        <Icon name="gmail" color="var(--lavender)" />
      </button>
    </div>
  );
}
