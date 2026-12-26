// The app with made-up mail, for the README screenshots (mise run screenshots).
// Nothing here talks to Gmail.
import ReactDOM from "react-dom/client";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { mockIPC } from "@tauri-apps/api/mocks";
import { App } from "../src/App";
import "../src/theme.css";

const HOUR = 3600_000;
const now = Date.now();
const WORK = "me@acme.example";
const HOME = "me@home.example";

const t = (id: string, account: string, from: string, subject: string, snippet: string, ago: number,
  extra: Partial<{ unread: boolean; starred: boolean; count: number; draft: boolean }> = {}) => ({
  id, account, from, fromEmail: from.toLowerCase().replace(/ /g, ".") + "@example.com", subject, snippet, date: now - ago * HOUR, count: 1,
  unread: false, starred: false, draft: false, ...extra,
});

// ?empty shows the empty inbox.
const empty = new URLSearchParams(location.search).has("empty");

const inbox = empty ? [] : [
  t("t1", WORK, "Anna Lind", "Q1 planning: agenda and owners", "First draft of the agenda is in. Can you take the hiring part?", 0.3, { unread: true, count: 3 }),
  t("t2", HOME, "Nordic Rail", "Your booking to Gothenburg", "Booking ABX-2210 · Fri 9 Jan · 07:42 from Stockholm C", 1.2, { unread: true }),
  t("t3", WORK, "Bo Ek", "Offsite venue shortlist", "Three places left. The one by the water has room for 40.", 3, { starred: true, count: 2 }),
  t("t4", HOME, "Cleo Ström", "Saturday dinner?", "We're making the lentil thing again. Bring nothing!", 5),
  t("t5", WORK, "Build bot", "main is green again", "All 214 checks passed on 4f2c1a9.", 9),
  t("t6", HOME, "Hyresgästföreningen", "Årsmöte 2027", "Välkommen till årsmötet den 12 februari.", 26, { unread: true }),
  t("t7", WORK, "David Berg", "Re: invoice 1043", "Paid this morning, thanks for the reminder.", 30),
];

const msg = (id: string, from: string, fromEmail: string, ago: number, text: string | null, html: string | null,
  extra: Record<string, unknown> = {}) => ({
  id, from, fromEmail, to: "me", cc: "", date: now - ago * HOUR, snippet: (text ?? "").slice(0, 80), unread: false,
  text, html, attachments: [], reply: { from: `${from} <${fromEmail}>`, to: WORK, cc: "", replyTo: "",
    messageId: `<${id}@x>`, references: "", subject: "Q1 planning: agenda and owners" }, ...extra,
});

const conversations: Record<string, unknown> = {
  t1: {
    id: "t1", account: WORK, subject: "Q1 planning: agenda and owners",
    messages: [
      msg("m1", "Anna Lind", "anna@acme.example", 20, "Kicking off Q1 planning. Draft agenda attached, comments welcome.", null),
      msg("m2", "Bo Ek", "bo@acme.example", 6, "Looks good. I'd move the budget review to day two.", null),
      msg("m3", "Anna Lind", "anna@acme.example", 0.3,
        "First draft of the agenda is in, with Bo's change.\n\nCan you take the hiring part? Half an hour is plenty: where we are, the two open roles, and what we need from everyone.\n\nThe venue is booked for the 14th. Coffee from 8:30.\n\nAnna", null,
        { unread: true, attachments: [
          { messageId: "m3", attachmentId: "a1", filename: "q1-agenda.pdf", mimeType: "application/pdf", size: 184_000 },
          { messageId: "m3", attachmentId: "a2", filename: "hiring-plan.xlsx", mimeType: "application/vnd.ms-excel", size: 42_000 },
        ] }),
    ],
  },
  t2: {
    id: "t2", account: HOME, subject: "Your booking to Gothenburg",
    messages: [msg("n1", "Nordic Rail", "tickets@nordicrail.example", 1.2, null,
      `<div style="font-family:Helvetica,Arial,sans-serif;max-width:560px">
        <h2 style="margin:0 0 4px">Your trip is booked</h2>
        <p style="color:#555;margin:0 0 16px">Booking ABX-2210</p>
        <table style="width:100%;border-collapse:collapse">
          <tr><td style="padding:8px 0;border-top:1px solid #ddd">Stockholm C → Göteborg C</td><td style="text-align:right;border-top:1px solid #ddd">Fri 9 Jan</td></tr>
          <tr><td style="padding:8px 0;border-top:1px solid #ddd">Departs 07:42, arrives 10:51</td><td style="text-align:right;border-top:1px solid #ddd">Car 4, seat 23</td></tr>
        </table>
        <p style="margin-top:16px"><a href="https://example.com/ticket" style="background:#1e66f5;color:#fff;padding:8px 14px;border-radius:6px;text-decoration:none">Show ticket</a></p>
      </div>`)],
  },
};

const labels: Record<string, { id: string; name: string }[]> = {
  [WORK]: [{ id: "L1", name: "Clients" }, { id: "L2", name: "Hiring" }, { id: "L3", name: "Receipts" }],
  [HOME]: [{ id: "L4", name: "Family" }, { id: "L5", name: "Receipts" }, { id: "L6", name: "Travel" }],
};

mockIPC((cmd, args) => {
  const a = (args ?? {}) as Record<string, unknown>;
  switch (cmd) {
    case "app_state": return {
      configPath: "~/.config/loft/config.toml", error: null, pollSeconds: 60, labelKeys: { r: "Receipts" },
      accounts: [
        { email: WORK, group: "Work", name: "Acme", signedIn: true },
        { email: HOME, group: "Personal", name: "Home", signedIn: true },
      ],
    };
    case "folded": return [];
    case "inbox": case "inbox_cached": return { threads: inbox, problems: [] };
    case "labels": return labels[a.account as string] ?? [];
    case "label_threads": return inbox.filter((x) => x.account === a.account).slice(0, 3);
    case "starred": return { threads: inbox.filter((x) => x.starred), problems: [] };
    case "search": return { threads: inbox.filter((x) => /invoice|booking/i.test(x.subject)), problems: [] };
    case "thread": return conversations[a.thread as string] ?? conversations.t1;
    case "images_off": return [];
    case "save_draft": return "r1";
    default: return null;
  }
});

const qc = new QueryClient({ defaultOptions: { queries: { retry: false, refetchOnWindowFocus: false } } });
ReactDOM.createRoot(document.getElementById("root")!).render(
  <QueryClientProvider client={qc}><App /></QueryClientProvider>,
);
