import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { clearMocks, mockIPC } from "@tauri-apps/api/mocks";
import { App } from "./App";
import type { AppView, Inbox } from "./api";

const view: AppView = {
  configPath: "/Users/p/.config/loft/config.toml",
  error: null,
  pollSeconds: 60,
  accounts: [
    { email: "me@acme.example", group: "Work", name: "Acme", signedIn: true },
    { email: "me@gmail.com", group: "Personal", name: "Private", signedIn: false },
  ],
};

const thread = (id: string, subject: string, date: number) => ({
  id, account: "me@acme.example", from: "Anna Lind", subject, snippet: "…", date, count: 1,
  unread: true, starred: false, draft: false,
});

let calls: [string, unknown][];

/** tinykeys needs both key and code, like a real keyboard sends. */
const press = (key: string, shiftKey = false) =>
  act(async () => {
    fireEvent.keyDown(window, { key, code: `Key${key.toUpperCase()}`, shiftKey });
  });
const row = (name: RegExp) => screen.queryByRole("option", { name });
let archiveFails: boolean;

function setup() {
  const inbox: Inbox = {
    threads: [thread("t1", "Q1 planning", 3000), thread("t2", "Offsite venue", 2000)],
    problems: [],
  };
  mockIPC((cmd, args) => {
    calls.push([cmd, args]);
    switch (cmd) {
      case "app_state": return view;
      case "inbox": return inbox;
      case "archive": if (archiveFails) throw "network down"; return null;
      case "unarchive": return null;
    }
  });
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(<QueryClientProvider client={qc}><App /></QueryClientProvider>);
}

describe("App", () => {
  beforeEach(() => {
    calls = [];
    archiveFails = false;
  });
  afterEach(() => {
    cleanup();
    clearMocks();
  });

  it("shows the unified inbox with groups and a sign-in line", async () => {
    setup();
    expect(await screen.findByRole("option", { name: /Q1 planning/ })).toBeTruthy();
    expect(screen.getByText("Work")).toBeTruthy();
    expect(screen.getByText("Personal")).toBeTruthy();
    expect(screen.getByText("Sign in")).toBeTruthy();
  });

  it("archives with a, then undoes with U", async () => {
    setup();
    await screen.findByRole("option", { name: /Q1 planning/ });
    await press("a");
    await waitFor(() => expect(row(/Q1 planning/)).toBeNull());
    expect(screen.getByText(/Archived "Q1 planning"/)).toBeTruthy();
    expect(calls).toContainEqual(["archive", { account: "me@acme.example", thread: "t1" }]);

    await press("U", true);
    await waitFor(() => expect(row(/Q1 planning/)).toBeTruthy());
    expect(calls).toContainEqual(["unarchive", { account: "me@acme.example", thread: "t1" }]);
  });

  it("puts the row back and shows a red line when archive fails", async () => {
    archiveFails = true;
    setup();
    await screen.findByRole("option", { name: /Q1 planning/ });
    await press("a");
    expect(await screen.findByRole("alert")).toBeTruthy();
    expect(row(/Q1 planning/)).toBeTruthy();
  });

  it("moves the selection with j", async () => {
    setup();
    await screen.findByRole("option", { name: /Q1 planning/ });
    await press("j");
    expect(screen.getByRole("option", { selected: true }).textContent).toContain("Offsite venue");
  });
});
