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
let imagesOff: string[];

const message = (id: string, from: string, fromEmail: string, text: string, unread: boolean) => ({
  id, from, fromEmail, to: "me", cc: "", date: 1000, snippet: text, unread, text, html: null, attachments: [],
});
const conversation = (id: string) => ({
  id, account: "me@acme.example", subject: id === "t1" ? "Q1 planning" : "Offsite venue",
  messages: [
    message(`${id}-m1`, "Anna Lind", "anna@x.se", "First draft, see https://example.com/agenda.", false),
    message(`${id}-m2`, "Bo Ek", "bo@x.se", "One note on hiring.", true),
  ],
});
const key = (k: string, code: string) =>
  act(async () => {
    fireEvent.keyDown(window, { key: k, code });
  });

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
      case "thread": return conversation((args as { thread: string }).thread);
      case "mark_read": return null;
      case "images_off": return imagesOff;
      case "set_images": {
        const { sender, on } = args as { sender: string; on: boolean };
        imagesOff = on ? imagesOff.filter((s) => s !== sender) : [...imagesOff, sender];
        return imagesOff;
      }
      case "open_in_gmail": return null;
    }
  });
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(<QueryClientProvider client={qc}><App /></QueryClientProvider>);
}

describe("App", () => {
  beforeEach(() => {
    calls = [];
    archiveFails = false;
    imagesOff = [];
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
  it("shows the selected conversation, unread and newest messages open", async () => {
    setup();
    expect(await screen.findByText("One note on hiring.")).toBeTruthy();
    // the read, older message is folded to its snippet line
    expect(screen.getByRole("button", { name: /Anna Lind/ }).getAttribute("aria-expanded")).toBe("false");
    expect(calls).toContainEqual(["thread", { account: "me@acme.example", thread: "t1" }]);
  });

  it("Enter marks read and lets j/k and o work on messages", async () => {
    setup();
    await screen.findByText("One note on hiring.");
    await key("Enter", "Enter");
    await waitFor(() => expect(calls).toContainEqual(["mark_read", { account: "me@acme.example", thread: "t1" }]));
    await press("k");
    await press("o");
    expect(await screen.findByText("https://example.com/agenda")).toBeTruthy();
    // j/k moved within the conversation, not the list
    expect(row(/Q1 planning/)?.getAttribute("aria-selected")).toBe("true");
    await key("Escape", "Escape");
    await press("j");
    await waitFor(() => expect(row(/Offsite venue/)?.getAttribute("aria-selected")).toBe("true"));
  });

  it("i turns images off for the selected message's sender, and B opens Gmail", async () => {
    setup();
    await screen.findByText("One note on hiring.");
    await press("i");
    await waitFor(() => expect(calls).toContainEqual(["set_images", { sender: "bo@x.se", on: false }]));
    expect(await screen.findByText("Images off for bo@x.se")).toBeTruthy();
    await press("i");
    await waitFor(() => expect(calls).toContainEqual(["set_images", { sender: "bo@x.se", on: true }]));
    await press("B", true);
    expect(calls).toContainEqual(["open_in_gmail", { account: "me@acme.example", thread: "t1" }]);
  });

  it("shows a tooltip with the shortcut on hover", async () => {
    setup();
    await screen.findByRole("option", { name: /Q1 planning/ });
    fireEvent.mouseOver(screen.getByRole("button", { name: "Archive" }));
    expect(await screen.findByRole("tooltip")).toHaveProperty("textContent", "Archive (a)");
  });
});
