import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { clearMocks, mockIPC } from "@tauri-apps/api/mocks";
import { App } from "./App";
import type { AppView, Inbox } from "./api";

let view: AppView = {
  configPath: "/Users/p/.config/loft/config.toml",
  error: null,
  pollSeconds: 60,
  labelKeys: { r: "Receipts" },
  accounts: [
    { email: "me@acme.example", group: "Work", name: "Acme", signedIn: true },
    { email: "me@gmail.com", group: "Personal", name: "Private", signedIn: false },
  ],
};

const thread = (id: string, subject: string, date: number, fromEmail = "anna@x.se") => ({
  id, account: "me@acme.example", from: "Anna Lind", fromEmail, subject, snippet: "…", date, count: 1,
  unread: true, starred: false, draft: false, inbox: true,
});

let calls: [string, unknown][];

/** tinykeys needs both key and code, like a real keyboard sends. */
const press = (key: string, shiftKey = false) =>
  act(async () => {
    fireEvent.keyDown(window, { key, code: `Key${key.toUpperCase()}`, shiftKey });
  });
const row = (name: RegExp) => screen.queryByRole("option", { name });
let archiveFails: boolean;
let imagesAllowed: string[];
let sendFails: boolean;
let inboxResult: () => Inbox | Promise<Inbox>;
let cached: Inbox;
let savedFolds: string[];
let spoofed: boolean;
/** The mock Snoozed list loses its row once the snooze is taken off. */
let wokenOrEnded: boolean;

const message = (id: string, from: string, fromEmail: string, text: string, unread: boolean) => ({
  id, from, fromEmail, to: "me", cc: "", date: 1000, snippet: text, unread, text, html: null, attachments: [],
  reply: {
    from: `${from} <${fromEmail}>`, to: "me@acme.example, Cleo <cleo@x.se>", cc: "", replyTo: "",
    messageId: `<${id}@x.se>`, references: "", subject: "Q1 planning",
  },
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
      case "inbox": return inboxResult ? inboxResult() : inbox;
      case "inbox_cached": return cached;
      case "folded": return savedFolds;
      case "set_folded":
        savedFolds = (args as { keys: string[] }).keys;
        return null;
      case "modify_labels": {
        const a = args as { remove: string[] };
        if (archiveFails && a.remove.includes("INBOX")) throw "network down";
        if (a.remove.includes("Label_9")) wokenOrEnded = true;
        return null;
      }
      case "trash": return null;
      case "labels": return [{ id: "Label_1", name: "Receipts" }, { id: "Label_2", name: "Travel" }];
      case "label_threads":
        return (args as { label: string }).label === "DRAFT"
          ? [{ ...thread("t8", "Half done", 1000), draft: true }]
          : [thread("t9", "Hotel booking", 1000)];
      case "starred": return {
        threads: [
          { ...thread("t5", "Lease papers", 900), starred: true },
          { ...thread("t6", "Passport", 800), account: "me@work2.example", starred: true },
          { ...thread("t4", "Holiday", 700), account: "me@gmail.com", starred: true },
        ],
        problems: [{ account: "me@gmail.com", message: "offline", signIn: false }],
      };
      case "snooze_label": return { id: "Label_9", name: `loft/snoozed/${(args as { moment: string }).moment}` };
      case "snoozed": return {
        threads: wokenOrEnded ? [] : [{ ...thread("t3", "Dentist", 600), inbox: false, unread: false, snoozed: { label: "Label_9", until: "2099-01-02T08:00" } }],
        problems: [],
      };
      case "create_label": return { id: "Label_3", name: (args as { name: string }).name };
      case "thread": {
        const c = conversation((args as { thread: string }).thread);
        if (spoofed) c.messages[1] = { ...c.messages[1], authWarning: "This sender failed DMARC." } as typeof c.messages[1];
        return c;
      }
      case "mark_read": return null;
      case "images_allowed": return imagesAllowed;
      case "set_images": {
        const { sender, on } = args as { sender: string; on: boolean };
        imagesAllowed = on ? [...imagesAllowed, sender] : imagesAllowed.filter((s) => s !== sender);
        return imagesAllowed;
      }
      case "open_in_gmail": return null;
      case "search": return { threads: [thread("t7", "Old invoice", 500)], problems: [] };
      case "save_draft": return "r-1";
      case "open_draft": return {
        account: "me@acme.example", draftId: "r-9", threadId: "t8", to: "bo@x.se", cc: "", subject: "Half done",
        text: "So far", html: "", inReplyTo: "", references: "", attachments: [],
      };
      case "send_draft":
        if (sendFails) throw "offline";
        return null;
    }
  });
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(<QueryClientProvider client={qc}><App /></QueryClientProvider>);
}

describe("App", () => {
  beforeEach(() => {
    calls = [];
    archiveFails = false;
    imagesAllowed = [];
    sendFails = false;
    inboxResult = undefined as unknown as typeof inboxResult;
    cached = { threads: [], problems: [] };
    savedFolds = [];
    wokenOrEnded = false;
    spoofed = false;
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
    expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t1", add: [], remove: ["INBOX"] }]);

    await press("U", true);
    await waitFor(() => expect(row(/Q1 planning/)).toBeTruthy());
    expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t1", add: ["INBOX"], remove: [] }]);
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

  it("l marks read and lets j/k and Enter work on messages", async () => {
    setup();
    await screen.findByText("One note on hiring.");
    await press("l");
    await waitFor(() => expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t1", add: [], remove: ["UNREAD"] }]));
    await press("k");
    await key("Enter", "Enter");
    expect(await screen.findByText("https://example.com/agenda")).toBeTruthy();
    // j/k moved within the conversation, not the list
    expect(row(/Q1 planning/)?.getAttribute("aria-selected")).toBe("true");
    await key("Escape", "Escape");
    await press("j");
    await waitFor(() => expect(row(/Offsite venue/)?.getAttribute("aria-selected")).toBe("true"));
  });

  describe("snooze", () => {
    it("z asks when, then archives the conversation under that time's label", async () => {
      setup();
      await screen.findByRole("option", { name: /Q1 planning/ });
      await press("z");
      const choices = within(screen.getByRole("dialog", { name: /Snooze/ })).getAllByRole("option");
      expect(choices[0].textContent).toMatch(/Later today/);
      expect(choices.some((c) => /^Tomorrow/.test(c.textContent ?? ""))).toBe(true);
      fireEvent.click(choices.find((c) => /^Tomorrow/.test(c.textContent ?? ""))!);
      await waitFor(() => expect(calls.find(([c]) => c === "snooze_label")).toBeTruthy());
      const asked = calls.find(([c]) => c === "snooze_label")![1] as { account: string; moment: string };
      expect(asked.account).toBe("me@acme.example");
      expect(asked.moment).toMatch(/^\d{4}-\d{2}-\d{2}T08:00$/);
      await waitFor(() => expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t1", add: ["Label_9"], remove: ["INBOX"] }]));
      await waitFor(() => expect(row(/Q1 planning/)).toBeNull());
      expect(row(/Offsite venue/)?.getAttribute("aria-selected")).toBe("true");
      expect(await screen.findByText(/Snoozed until Tomorrow 08:00/)).toBeTruthy();
    });

    it("Escape closes the picker without snoozing", async () => {
      setup();
      await screen.findByRole("option", { name: /Q1 planning/ });
      await press("z");
      await key("Escape", "Escape");
      expect(screen.queryByRole("dialog", { name: /Snooze/ })).toBeNull();
      expect(calls.find(([c]) => c === "snooze_label")).toBeUndefined();
    });

    it("gz lists what is snoozed with the time it comes back; archiving ends the snooze", async () => {
      setup();
      await screen.findByRole("option", { name: /Q1 planning/ });
      await press("g");
      await press("z");
      expect(await screen.findByText(/Dentist/)).toBeTruthy();
      expect(screen.getByText(/Jan 08:00|Today|Tomorrow|Sat|Sun|Mon|Tue|Wed|Thu|Fri/, { selector: ".date" })).toBeTruthy();
      expect(calls).toContainEqual(["snoozed", {}]);
      await press("a");
      await waitFor(() => expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t3", add: [], remove: ["Label_9"] }]));
      await waitFor(() => expect(row(/Dentist/)).toBeNull());
    });

    it("m to the inbox from Snoozed brings it back now", async () => {
      setup();
      await screen.findByRole("option", { name: /Q1 planning/ });
      await press("g");
      await press("z");
      await screen.findByText(/Dentist/);
      await press("m");
      const box = await screen.findByRole("textbox", { name: /Move to label/ });
      fireEvent.change(box, { target: { value: "Inbox" } });
      fireEvent.keyDown(box, { key: "Enter", code: "Enter" });
      await waitFor(() => expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t3", add: ["INBOX"], remove: ["Label_9"] }]));
    });
  });

  it("i allows remote images for the selected message's sender, and B opens Gmail", async () => {
    setup();
    await screen.findByText("One note on hiring.");
    await press("i");
    await waitFor(() => expect(calls).toContainEqual(["set_images", { sender: "bo@x.se", on: true }]));
    expect(await screen.findByText("Images on for bo@x.se")).toBeTruthy();
    await press("i");
    await waitFor(() => expect(calls).toContainEqual(["set_images", { sender: "bo@x.se", on: false }]));
    await press("B", true);
    expect(calls).toContainEqual(["open_in_gmail", { account: "me@acme.example", thread: "t1" }]);
  });

  it("shows a tooltip with the shortcut on hover", async () => {
    setup();
    await screen.findByRole("option", { name: /Q1 planning/ });
    fireEvent.mouseOver(within(screen.getByRole("toolbar")).getByRole("button", { name: "Archive" }));
    expect(await screen.findByRole("tooltip")).toHaveProperty("textContent", "Archive (a)");
  });
  it("x marks rows and d deletes all marked, U brings them back", async () => {
    setup();
    await screen.findByRole("option", { name: /Q1 planning/ });
    await press("x");
    await press("x");
    await press("d");
    await waitFor(() => expect(row(/Q1 planning/)).toBeNull());
    expect(row(/Offsite venue/)).toBeNull();
    expect(screen.getByText("Deleted 2 conversations")).toBeTruthy();
    expect(calls).toContainEqual(["trash", { account: "me@acme.example", thread: "t2", back: false }]);
    await press("U", true);
    await waitFor(() => expect(row(/Offsite venue/)).toBeTruthy());
    expect(calls).toContainEqual(["trash", { account: "me@acme.example", thread: "t1", back: true }]);
  });

  it("s stars and u toggles unread", async () => {
    setup();
    await screen.findByText("One note on hiring.");
    await press("s");
    expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t1", add: ["STARRED"], remove: [] }]);
    await waitFor(() => expect(screen.getByRole("button", { name: "Star" }).getAttribute("aria-pressed")).toBe("true"));
    await press("u");
    expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t1", add: [], remove: ["UNREAD"] }]);
    await press("u");
    expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t1", add: ["UNREAD"], remove: [] }]);
  });

  it("M then a configured key moves to that label", async () => {
    setup();
    await screen.findByRole("option", { name: /Q1 planning/ });
    await waitFor(() => expect(calls.some(([c]) => c === "labels")).toBe(true));
    await press("M", true);
    await press("r");
    await waitFor(() => expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t1", add: ["Label_1"], remove: ["INBOX"] }]));
    await waitFor(() => expect(row(/Q1 planning/)).toBeNull());
  });

  it("m opens a picker that moves to the chosen label", async () => {
    setup();
    await screen.findByRole("option", { name: /Q1 planning/ });
    await press("m");
    const input = await screen.findByRole("textbox", { name: /Move to label/ });
    fireEvent.change(input, { target: { value: "trav" } });
    fireEvent.keyDown(input, { key: "Enter", code: "Enter" });
    await waitFor(() => expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t1", add: ["Label_2"], remove: ["INBOX"] }]));
  });

  it(". repeats the last archive on the next conversation", async () => {
    setup();
    await screen.findByRole("option", { name: /Q1 planning/ });
    await press("a");
    await waitFor(() => expect(row(/Q1 planning/)).toBeNull());
    await key(".", "Period");
    await waitFor(() => expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t2", add: [], remove: ["INBOX"] }]));
  });

  it(". repeats a move picked with m, and stars rather than toggles", async () => {
    setup();
    await screen.findByRole("option", { name: /Q1 planning/ });
    await waitFor(() => expect(calls.some(([c]) => c === "labels")).toBe(true));
    await press("m");
    const input = await screen.findByRole("textbox", { name: /Move to label/ });
    fireEvent.change(input, { target: { value: "trav" } });
    fireEvent.keyDown(input, { key: "Enter", code: "Enter" });
    await waitFor(() => expect(row(/Q1 planning/)).toBeNull());
    await key(".", "Period");
    await waitFor(() => expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t2", add: ["Label_2"], remove: ["INBOX"] }]));
  });

  it(". repeats a move to Inbox, which is not among the account's own labels", async () => {
    setup();
    await screen.findByRole("option", { name: /Q1 planning/ });
    await press("g");
    await press("s");
    await screen.findByRole("heading", { name: /All starred/ });
    const moved = () => calls.filter(([c, a]) => c === "modify_labels" && (a as { add: string[] }).add.includes("INBOX")).length;
    await waitFor(() => expect(screen.getAllByRole("option").length).toBeGreaterThan(0));
    await press("m");
    const input = await screen.findByRole("textbox", { name: /Move to label/ });
    fireEvent.change(input, { target: { value: "inbox" } });
    fireEvent.keyDown(input, { key: "Enter", code: "Enter" });
    await waitFor(() => expect(moved()).toBe(1));
    await key(".", "Period");
    await waitFor(() => expect(moved()).toBe(2));
    expect(screen.queryByText(/has no label/)).toBeNull();
  });

  it("an account's inbox hint names the g key that really goes there", async () => {
    const saved = view;
    // groups that interleave: Work, Personal, Work. g2 is the Personal one in the config.
    view = { ...view, accounts: [
      { email: "me@acme.example", group: "Work", name: "Acme", signedIn: true },
      { email: "me@gmail.com", group: "Personal", name: "Private", signedIn: true },
      { email: "me@work2.example", group: "Work", name: "Second", signedIn: true },
    ] };
    try {
      setup();
      await screen.findByRole("option", { name: /Q1 planning/ });
      const tips = Array.from(document.querySelectorAll("[data-tip^='Only']")).map((e) => e.getAttribute("data-tip"));
      expect(tips).toEqual(["Only Acme's inbox (g1)", "Only Second's inbox (g3)", "Only Private's inbox (g2)"]);
    } finally {
      view = saved;
    }
  });

  it("gI and gS open a group's inbox and starred, and again the next group's", async () => {
    const saved = view;
    view = { ...view, accounts: [
      { email: "me@acme.example", group: "Work", name: "Acme", signedIn: true },
      { email: "me@work2.example", group: "Work", name: "Second", signedIn: true },
      { email: "me@gmail.com", group: "Personal", name: "Private", signedIn: true },
    ] };
    try {
      inboxResult = () => ({ threads: [thread("t1", "Q1 planning", 3000), { ...thread("t3", "Home loan", 2500), account: "me@gmail.com" }], problems: [] });
      setup();
      await screen.findByRole("option", { name: /Q1 planning/ });
      expect(row(/Home loan/)).not.toBeNull();
      await press("g");
      await press("I", true);
      await screen.findByRole("heading", { name: /Work inbox/ });
      expect(row(/Q1 planning/)).not.toBeNull();
      expect(row(/Home loan/)).toBeNull();
      await act(async () => { await new Promise((r) => setTimeout(r, 1100)); }); // tinykeys keeps half a sequence for a second after one fires
      await press("g");
      await press("S", true);
      await screen.findByRole("heading", { name: /Work starred/ });
      await screen.findByRole("option", { name: /Passport/ });
      expect(row(/Lease papers/)).not.toBeNull();
      expect(row(/Holiday/)).toBeNull();
      await act(async () => { await new Promise((r) => setTimeout(r, 1100)); });
      await press("g");
      await press("S", true);
      await screen.findByRole("heading", { name: /Personal starred/ });
      await screen.findByRole("option", { name: /Holiday/ });
      expect(row(/Passport/)).toBeNull();
    } finally {
      view = saved;
    }
  });

  it(". after s stars the next conversation instead of toggling", async () => {
    setup();
    await screen.findByRole("option", { name: /Q1 planning/ });
    await press("s");
    await press("j");
    await key(".", "Period");
    await waitFor(() => expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t2", add: ["STARRED"], remove: [] }]));
    await press("k");
    await key(".", "Period");
    expect(calls.filter(([c, a]) => c === "modify_labels" && (a as { thread: string }).thread === "t1")).toHaveLength(2);
    expect(calls).not.toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t1", add: [], remove: ["STARRED"] }]);
  });

  it("Space, Ctrl-f and Ctrl-b scroll the message a screen from the list", async () => {
    const scrolls: number[] = [];
    const orig = Element.prototype.scrollBy;
    Element.prototype.scrollBy = function (this: Element, o?: ScrollToOptions | number) {
      if (typeof o === "object" && this.classList.contains("pane-body")) scrolls.push(o.top ?? 0);
    } as typeof Element.prototype.scrollBy;
    try {
      setup();
      await screen.findByText(/One note on hiring/);
      const pane = document.querySelector(".pane-body")!;
      Object.defineProperty(pane, "clientHeight", { value: 500, configurable: true });
      await key(" ", "Space");
      await act(async () => {
        fireEvent.keyDown(window, { key: "f", code: "KeyF", ctrlKey: true });
        fireEvent.keyDown(window, { key: "b", code: "KeyB", ctrlKey: true });
      });
      expect(scrolls).toEqual([440, 440, -440]);
      // still in the list: j moves the selection, not the message
      await press("j");
      expect(screen.getByRole("option", { name: /Offsite venue/ }).getAttribute("aria-selected")).toBe("true");
    } finally {
      Element.prototype.scrollBy = orig;
    }
  });

  it("* marks everything from the sender, a archives them all, * again unmarks", async () => {
    inboxResult = () => ({
      threads: [thread("t1", "Q1 planning", 3000), thread("t2", "Offsite venue", 2000, "bo@x.se"), thread("t3", "Agenda", 1000)],
      problems: [],
    });
    setup();
    await screen.findByRole("option", { name: /Agenda/ });
    await key("*", "Digit8");
    expect(screen.getByText("Marked 2 from anna@x.se")).toBeTruthy();
    await key("*", "Digit8");
    expect(screen.getByText("Unmarked 2 from anna@x.se")).toBeTruthy();
    await key("*", "Digit8");
    await press("a");
    await waitFor(() => expect(row(/Agenda/)).toBeNull());
    expect(row(/Q1 planning/)).toBeNull();
    expect(row(/Offsite venue/)).toBeTruthy();
    expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t3", add: [], remove: ["INBOX"] }]);
  });

  it("shows a label from the sidebar and the cheat sheet on ?", async () => {
    setup();
    fireEvent.click(await screen.findByRole("button", { name: /Travel/ }));
    expect(await screen.findByRole("option", { name: /Hotel booking/ })).toBeTruthy();
    expect(calls).toContainEqual(["label_threads", { account: "me@acme.example", label: "Label_2" }]);
    await act(async () => {
      fireEvent.keyDown(window, { key: "?", code: "Slash", shiftKey: true });
    });
    expect(screen.getByRole("dialog", { name: "Keyboard shortcuts" })).toBeTruthy();
    await key("Escape", "Escape");
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  describe("composer", () => {
    it("c opens a new mail, and Cmd-w saves it to Drafts and closes", async () => {
      setup();
      await screen.findByRole("option", { name: /Q1 planning/ });
      await press("c");
      const to = await screen.findByLabelText("To");
      fireEvent.change(to, { target: { value: "bo@x.se" } });
      fireEvent.change(screen.getByLabelText("Subject"), { target: { value: "Lunch" } });
      await act(async () => {
        fireEvent.keyDown(to, { key: "w", code: "KeyW", metaKey: true });
      });
      await waitFor(() => expect(screen.queryByLabelText("To")).toBeNull());
      const saved = calls.find(([c]) => c === "save_draft")?.[1] as { draft: { to: string; subject: string; account: string } };
      expect(saved.draft).toMatchObject({ to: "bo@x.se", subject: "Lunch", account: "me@acme.example" });
      expect(screen.getByText("Saved to Drafts")).toBeTruthy();
    });

    it("keeps the same editor when autosave gives the draft an id", async () => {
      setup();
      await screen.findByRole("option", { name: /Q1 planning/ });
      await press("c");
      const subject = await screen.findByLabelText("Subject");
      vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
      try {
        fireEvent.change(subject, { target: { value: "Lunch" } });
        await act(async () => {
          vi.advanceTimersByTime(5000);
        });
      } finally {
        vi.useRealTimers();
      }
      await waitFor(() => expect(calls.some(([c]) => c === "save_draft")).toBe(true));
      await screen.findByText("Saved to Drafts");
      // a new editor would be a new field: the cursor would jump out of the body
      expect(screen.getByLabelText("Subject")).toBe(subject);
    });

    it("closes an empty composer without saving", async () => {
      setup();
      await screen.findByRole("option", { name: /Q1 planning/ });
      await press("c");
      await screen.findByLabelText("To");
      fireEvent.click(screen.getByRole("button", { name: "Close composer" }));
      await waitFor(() => expect(screen.queryByLabelText("To")).toBeNull());
      expect(calls.some(([c]) => c === "save_draft")).toBe(false);
    });

    it("r replies to everyone and sends", async () => {
      setup();
      await screen.findByText("One note on hiring.");
      await press("r");
      expect(((await screen.findByLabelText("To")) as HTMLInputElement).value).toBe("Bo Ek <bo@x.se>");
      expect((screen.getByLabelText("Cc") as HTMLInputElement).value).toBe("Cleo <cleo@x.se>");
      expect((screen.getByLabelText("Subject") as HTMLInputElement).value).toBe("Re: Q1 planning");
      fireEvent.click(screen.getByRole("button", { name: "Send" }));
      await waitFor(() => expect(screen.queryByLabelText("To")).toBeNull());
      const sent = calls.find(([c]) => c === "send_draft")?.[1] as { draft: { threadId: string; inReplyTo: string; html: string } };
      expect(sent.draft).toMatchObject({ threadId: "t1", inReplyTo: "<t1-m2@x.se>" });
      expect(sent.draft.html).toContain("wrote:");
      expect(screen.getByText(/Sent "Re: Q1 planning"/)).toBeTruthy();
    });

    it("keeps the composer and offers Retry when sending fails", async () => {
      sendFails = true;
      setup();
      await screen.findByText("One note on hiring.");
      await press("f");
      fireEvent.change(await screen.findByLabelText("To"), { target: { value: "cleo@x.se" } });
      fireEvent.click(screen.getByRole("button", { name: "Send" }));
      expect((await screen.findByRole("alert")).textContent).toContain("offline");
      expect(screen.getByLabelText("To")).toBeTruthy();
      sendFails = false;
      fireEvent.click(screen.getByRole("button", { name: "Retry" }));
      await waitFor(() => expect(screen.queryByLabelText("To")).toBeNull());
    });
  });

  describe("search", () => {
    it("/ searches all accounts, delete takes a row out, Esc goes back to the inbox", async () => {
      setup();
      await screen.findByRole("option", { name: /Q1 planning/ });
      await key("/", "Slash");
      const box = screen.getByRole("textbox", { name: "Search mail" });
      expect(document.activeElement).toBe(box);
      fireEvent.change(box, { target: { value: "from:anna invoice" } });
      fireEvent.keyDown(box, { key: "Enter", code: "Enter" });
      expect(await screen.findByRole("option", { name: /Old invoice/ })).toBeTruthy();
      expect(calls).toContainEqual(["search", { query: "from:anna invoice", account: null }]);
      expect(row(/Q1 planning/)).toBeNull();
      expect(screen.getByText(/“from:anna invoice” in all accounts/)).toBeTruthy();

      await press("a");
      expect(row(/Old invoice/)).toBeTruthy();
      await press("d");
      await waitFor(() => expect(row(/Old invoice/)).toBeNull());

      await key("Escape", "Escape");
      expect(await screen.findByRole("option", { name: /Q1 planning/ })).toBeTruthy();
      expect((box as HTMLInputElement).value).toBe("");
    });

    it("searches only the account whose inbox is open", async () => {
      setup();
      await screen.findByRole("option", { name: /Q1 planning/ });
      await key("g", "KeyG");
      await key("1", "Digit1");
      const box = screen.getByRole("textbox", { name: "Search mail" });
      fireEvent.change(box, { target: { value: "hotel" } });
      fireEvent.keyDown(box, { key: "Enter", code: "Enter" });
      await waitFor(() => expect(calls).toContainEqual(["search", { query: "hotel", account: "me@acme.example" }]));
      expect(await screen.findByText(/“hotel” in Acme/)).toBeTruthy();
    });
  });

  it("h and l move between panes; j/k, l and Enter drive the mailboxes", async () => {
    setup();
    await screen.findByRole("option", { name: /Q1 planning/ });
    const nav = screen.getByRole("navigation", { name: "Mailboxes" });
    const list = screen.getByRole("region", { name: "Conversations" });
    const cursor = () => nav.querySelector(".cursor")?.textContent;
    expect(list.className).toContain("is-active");
    await press("h");
    expect(nav.className).toContain("is-active");
    expect(list.className).not.toContain("is-active");
    expect(cursor()).toMatch(/All inboxes/);
    for (let i = 0; i < 6; i++) await press("j");
    expect(cursor()).toBe("Starred");
    await press("l");
    await waitFor(() => expect(calls).toContainEqual(["label_threads", { account: "me@acme.example", label: "STARRED" }]));
    expect(list.className).toContain("is-active");
    await press("h");
    expect(cursor()).toBe("Starred");
    // Enter on an account's line folds it, and again unfolds it
    await press("k");
    await press("k");
    expect(cursor()).toMatch(/Acme/);
    await key("Enter", "Enter");
    const acme = screen.getByRole("button", { name: /^A\s*Acme/ });
    expect(acme.getAttribute("aria-expanded")).toBe("false");
    expect(cursor()).toMatch(/Acme/);
    await key("Enter", "Enter");
    expect(acme.getAttribute("aria-expanded")).toBe("true");
    await key("Escape", "Escape");
    expect(list.className).toContain("is-active");
    await press("l");
    expect(document.querySelector("main")!.className).toContain("is-active");
  });

  it("remembers folded sidebar sections", async () => {
    setup();
    const work = await screen.findByRole("button", { name: /^Work/ });
    fireEvent.click(work);
    expect(work.getAttribute("aria-expanded")).toBe("false");
    cleanup();
    setup();
    expect((await screen.findByRole("button", { name: /^Work/ })).getAttribute("aria-expanded")).toBe("false");
    expect(screen.getByRole("button", { name: /^Personal/ }).getAttribute("aria-expanded")).toBe("true");
  });

  describe("startup and refresh", () => {
    it("shows the saved inbox at once, and says Loading rather than an empty inbox before the first sync", async () => {
      let answer: (v: Inbox) => void = () => {};
      inboxResult = () => new Promise((r) => (answer = r));
      cached = { threads: [thread("t1", "Q1 planning", 3000)], problems: [] };
      setup();
      expect(await screen.findByRole("option", { name: /Q1 planning/ })).toBeTruthy();
      expect(screen.getByRole("button", { name: "Refresh" }).className).toContain("spinning");
      await act(async () => answer({ threads: [thread("t2", "Offsite venue", 2000)], problems: [] }));
      expect(await screen.findByRole("option", { name: /Offsite venue/ })).toBeTruthy();
      expect(row(/Q1 planning/)).toBeNull();
    });

    it("says Loading, not an empty inbox, when nothing is saved yet", async () => {
      inboxResult = () => new Promise(() => {});
      setup();
      expect(await screen.findByText("Loading…")).toBeTruthy();
      expect(screen.queryByText("Nothing in flight")).toBeNull();
    });

    it("keeps an account's rows when its sync fails", async () => {
      inboxResult = () => ({ threads: [thread("t1", "Q1 planning", 3000)], problems: [] });
      setup();
      await screen.findByRole("option", { name: /Q1 planning/ });
      inboxResult = () => ({ threads: [], problems: [{ account: "me@acme.example", message: "quota", signIn: false }] });
      await press("R", true);
      await waitFor(() => expect(calls.filter(([c]) => c === "inbox").length).toBe(2));
      await waitFor(() => expect(screen.getByRole("button", { name: "Refresh" }).className).not.toContain("spinning"));
      expect(row(/Q1 planning/)).toBeTruthy();
    });
  });

  it("Cmd-p toggles the preview from the editor, and Cmd-Enter sends once", async () => {
    setup();
    await screen.findByRole("option", { name: /Q1 planning/ });
    await press("c");
    fireEvent.change(await screen.findByLabelText("To"), { target: { value: "bo@x.se" } });
    const editor = document.querySelector(".cm-content") as HTMLElement;
    await act(async () => {
      fireEvent.keyDown(editor, { key: "p", code: "KeyP", metaKey: true });
    });
    expect(screen.getByRole("button", { name: "Preview" }).getAttribute("aria-pressed")).toBe("true");
    expect(document.activeElement?.className).toBe("preview");
    await act(async () => {
      fireEvent.keyDown(document.activeElement!, { key: "p", code: "KeyP", metaKey: true });
    });
    expect(screen.getByRole("button", { name: "Markdown" }).getAttribute("aria-pressed")).toBe("true");
    await act(async () => {
      fireEvent.keyDown(editor, { key: "Enter", code: "Enter", metaKey: true });
    });
    await waitFor(() => expect(screen.queryByLabelText("To")).toBeNull());
    expect(calls.filter(([c]) => c === "send_draft").length).toBe(1);
  });

  it("each account has Starred, Drafts and Sent", async () => {
    setup();
    fireEvent.click(await screen.findByRole("button", { name: "Drafts" }));
    await waitFor(() => expect(calls).toContainEqual(["label_threads", { account: "me@acme.example", label: "DRAFT" }]));
    expect(await screen.findByText(/Drafts · Acme/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Sent" }));
    await waitFor(() => expect(calls).toContainEqual(["label_threads", { account: "me@acme.example", label: "SENT" }]));
    fireEvent.click(screen.getByRole("button", { name: "Starred" }));
    await waitFor(() => expect(calls).toContainEqual(["label_threads", { account: "me@acme.example", label: "STARRED" }]));
  });

  it("gs shows every account's starred, says which account failed, and s takes a row out", async () => {
    setup();
    await screen.findByRole("option", { name: /Q1 planning/ });
    await press("g");
    await press("s");
    expect(await screen.findByRole("option", { name: /Lease papers/ })).toBeTruthy();
    expect(row(/Q1 planning/)).toBeNull();
    expect(screen.getByText(/Starred in Private: offline/)).toBeTruthy();
    await press("a");
    expect(row(/Lease papers/)).toBeTruthy();
    await press("s");
    await waitFor(() => expect(row(/Lease papers/)).toBeNull());
    await press("U", true);
    expect(await screen.findByRole("option", { name: /Lease papers/ })).toBeTruthy();
  });

  it("lists Archive and Trash, and d in the trash does nothing", async () => {
    setup();
    const nav = await screen.findByRole("navigation", { name: "Mailboxes" });
    fireEvent.click(await within(nav).findByRole("button", { name: "Archive" }));
    await waitFor(() => expect(calls).toContainEqual(["label_threads", { account: "me@acme.example", label: "ARCHIVE" }]));
    fireEvent.click(screen.getByRole("button", { name: "Trash" }));
    await waitFor(() => expect(calls).toContainEqual(["label_threads", { account: "me@acme.example", label: "TRASH" }]));
    await screen.findByRole("option", { name: /Hotel booking/ });
    await press("d");
    expect(screen.getByText(/Already in the trash/)).toBeTruthy();
    expect(calls.some(([c]) => c === "trash")).toBe(false);
    await press("m");
    fireEvent.click(await screen.findByRole("option", { name: "Inbox" }));
    await waitFor(() => expect(calls).toContainEqual(["modify_labels", { account: "me@acme.example", thread: "t9", add: ["INBOX"], remove: ["TRASH"] }]));
    await waitFor(() => expect(row(/Hotel booking/)).toBeNull());
  });

  it("Enter in Drafts opens the draft in the composer", async () => {
    setup();
    fireEvent.click(await screen.findByRole("button", { name: "Drafts" }));
    await screen.findByRole("option", { name: /Half done/ });
    await key("Enter", "Enter");
    expect(((await screen.findByLabelText("Subject")) as HTMLInputElement).value).toBe("Half done");
    expect(calls).toContainEqual(["open_draft", { account: "me@acme.example", thread: "t8" }]);
  });

  it("warns on a message that failed Gmail's sender checks", async () => {
    spoofed = true;
    setup();
    expect((await screen.findByRole("note")).textContent).toContain("failed DMARC");
  });
});
