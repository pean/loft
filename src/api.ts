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

export const api = {
  appState: () => invoke<AppView>("app_state"),
  reloadConfig: () => invoke<AppView>("reload_config"),
  signIn: (email: string) => invoke<AppView>("sign_in", { email }),
  inbox: () => invoke<Inbox>("inbox"),
  archive: (t: Pick<Thread, "account" | "id">) => invoke<void>("archive", { account: t.account, thread: t.id }),
  unarchive: (t: Pick<Thread, "account" | "id">) => invoke<void>("unarchive", { account: t.account, thread: t.id }),
};
