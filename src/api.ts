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
}

export interface Thread {
  id: string;
  /** The account's email. */
  account: string;
  from: string;
  subject: string;
  snippet: string;
  /** Newest message, ms since the epoch. */
  date: number;
  count: number;
  unread: boolean;
  starred: boolean;
  draft: boolean;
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
  /** Lowercased address: images on/off is remembered by it. */
  fromEmail: string;
  to: string;
  cc: string;
  date: number;
  snippet: string;
  unread: boolean;
  text: string | null;
  html: string | null;
  attachments: Attachment[];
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
  archive: (t: Ref) => invoke<void>("archive", { account: t.account, thread: t.id }),
  unarchive: (t: Ref) => invoke<void>("unarchive", { account: t.account, thread: t.id }),
  thread: (t: Ref) => invoke<Conversation>("thread", { account: t.account, thread: t.id }),
  markRead: (t: Ref) => invoke<void>("mark_read", { account: t.account, thread: t.id }),
  imagesOff: () => invoke<string[]>("images_off"),
  setImages: (sender: string, on: boolean) => invoke<string[]>("set_images", { sender, on }),
  openLink: (url: string) => invoke<void>("open_link", { url }),
  openInGmail: (t: Ref) => invoke<void>("open_in_gmail", { account: t.account, thread: t.id }),
  openAttachment: (account: string, attachment: Attachment) =>
    invoke<void>("open_attachment", { account, attachment }),
  downloadAttachments: (account: string, attachments: Attachment[]) =>
    invoke<string[]>("download_attachments", { account, attachments }),
};
