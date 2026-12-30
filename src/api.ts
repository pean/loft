// Typed wrappers around the Rust commands in src-tauri/src/lib.rs.
import { invoke } from "@tauri-apps/api/core";

export interface Account {
  email: string;
  group: string;
  name: string;
  signedIn: boolean;
}

export interface AppView {
  configPath: string;
  /** Set when the config or the OAuth client file can't be used. */
  error: string | null;
  accounts: Account[];
  pollSeconds: number;
  /** Key after M → label name. */
  labelKeys: Record<string, string>;
}

export interface Label {
  id: string;
  name: string;
}

export interface Thread {
  id: string;
  /** The account's email. */
  account: string;
  from: string;
  /** Who started the conversation, lowercased; empty when it was me. */
  fromEmail: string;
  subject: string;
  snippet: string;
  /** Newest message, ms since the epoch. */
  date: number;
  count: number;
  unread: boolean;
  starred: boolean;
  draft: boolean;
  /** Still in the inbox; a conversation found by search or in a label may not be. */
  inbox: boolean;
  /** Set in the Snoozed mailbox: the label that holds it, and when it comes back (`YYYY-MM-DDTHH:MM`). */
  snoozed?: { label: string; until: string } | null;
}

export interface Problem {
  account: string;
  message: string;
  /** The fix is signing in again. */
  signIn: boolean;
}

export interface Inbox {
  threads: Thread[];
  problems: Problem[];
}

export interface Attachment {
  messageId: string;
  attachmentId: string;
  filename: string;
  mimeType: string;
  size: number;
}

export interface Message {
  id: string;
  /** Display name, or "me". */
  from: string;
  /** Lowercased address: allowing remote images is remembered by it. */
  fromEmail: string;
  to: string;
  cc: string;
  date: number;
  snippet: string;
  unread: boolean;
  text: string | null;
  html: string | null;
  attachments: Attachment[];
  reply: ReplyHeaders;
  /** Set when Gmail's sender checks (SPF, DKIM, DMARC) failed. */
  authWarning?: string | null;
}

export interface ReplyHeaders {
  from: string;
  to: string;
  cc: string;
  replyTo: string;
  messageId: string;
  references: string;
  subject: string;
}

export type DraftAttachment =
  | { kind: "file"; path: string; name: string; size: number }
  | ({ kind: "gmail" } & Attachment);

export interface Draft {
  account: string;
  draftId: string | null;
  threadId: string | null;
  to: string;
  cc: string;
  subject: string;
  /** Markdown. */
  text: string;
  html: string;
  inReplyTo: string;
  references: string;
  attachments: DraftAttachment[];
}

export interface Conversation {
  id: string;
  account: string;
  subject: string;
  messages: Message[];
}

type Ref = Pick<Thread, "account" | "id">;

export const api = {
  appState: () => invoke<AppView>("app_state"),
  reloadConfig: () => invoke<AppView>("reload_config"),
  signIn: (email: string) => invoke<AppView>("sign_in", { email }),
  inbox: () => invoke<Inbox>("inbox"),
  starred: () => invoke<Inbox>("starred"),
  snoozed: () => invoke<Inbox>("snoozed"),
  /** The label that snoozes to `moment` (`YYYY-MM-DDTHH:MM`) in the account, made when it isn't there yet. */
  snoozeLabel: (account: string, moment: string) => invoke<Label>("snooze_label", { account, moment }),
  search: (query: string, account: string | null) => invoke<Inbox>("search", { query, account }),
  folded: () => invoke<string[]>("folded"),
  setFolded: (keys: string[]) => invoke<null>("set_folded", { keys }),
  inboxCached: () => invoke<Inbox>("inbox_cached"),
  modifyLabels: (t: Ref, add: string[], remove: string[]) =>
    invoke<void>("modify_labels", { account: t.account, thread: t.id, add, remove }),
  trash: (t: Ref, back: boolean) => invoke<void>("trash", { account: t.account, thread: t.id, back }),
  labels: (account: string) => invoke<Label[]>("labels", { account }),
  createLabel: (account: string, name: string) => invoke<Label>("create_label", { account, name }),
  labelThreads: (account: string, label: string) => invoke<Thread[]>("label_threads", { account, label }),
  thread: (t: Ref) => invoke<Conversation>("thread", { account: t.account, thread: t.id }),
  imagesAllowed: () => invoke<string[]>("images_allowed"),
  setImages: (sender: string, on: boolean) => invoke<string[]>("set_images", { sender, on }),
  openLink: (url: string) => invoke<void>("open_link", { url }),
  openInGmail: (t: Ref) => invoke<void>("open_in_gmail", { account: t.account, thread: t.id }),
  openAttachment: (account: string, attachment: Attachment) =>
    invoke<void>("open_attachment", { account, attachment }),
  pickFiles: () => invoke<{ path: string; name: string; size: number }[]>("pick_files"),
  saveDraft: (draft: Draft) => invoke<string>("save_draft", { draft }),
  sendDraft: (draft: Draft) => invoke<void>("send_draft", { draft }),
  openDraft: (t: Ref) => invoke<Draft | null>("open_draft", { account: t.account, thread: t.id }),
  downloadAttachments: (account: string, attachments: Attachment[]) =>
    invoke<string[]>("download_attachments", { account, attachments }),
};
