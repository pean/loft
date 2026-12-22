import { describe, expect, it } from "vitest";
import type { Conversation, Message } from "./api";
import { quoteDate, forwardDraft, isEmpty, newDraft, render, replyDraft, splitAddresses } from "./compose";

const msg = (over: Partial<Message["reply"]> = {}, rest: Partial<Message> = {}): Message => ({
  id: "m1", from: "Anna", fromEmail: "anna@x.se", to: "", cc: "", date: 0, snippet: "", unread: false,
  text: "Hi\n\nSee you", html: null, attachments: [],
  reply: { from: "Anna <anna@x.se>", to: "me@acme.example, bo@x.se", cc: "Cleo <cleo@x.se>, anna@x.se",
    replyTo: "", messageId: "<m1@x>", references: "<m0@x>", subject: "Plan", ...over },
  ...rest,
});
const conv = (m: Message): Conversation => ({ id: "t1", account: "me@acme.example", subject: "Plan", messages: [m] });
const me = ["me@acme.example"];

describe("splitAddresses", () => {
  it("keeps commas inside quotes and angle brackets", () => {
    expect(splitAddresses('"Ek, Bo" <bo@x.se>, anna@x.se; <c,d@x.se>')).toEqual(['"Ek, Bo" <bo@x.se>', "anna@x.se", "<c,d@x.se>"]);
  });
});

describe("replyDraft", () => {
  it("replies to the sender and copies everyone else, never me or twice", () => {
    const d = replyDraft(conv(msg()), msg(), me);
    expect(d.to).toBe("Anna <anna@x.se>");
    expect(d.cc).toBe("bo@x.se, Cleo <cleo@x.se>");
    expect(d.subject).toBe("Re: Plan");
    expect(d.inReplyTo).toBe("<m1@x>");
    expect(d.threadId).toBe("t1");
    expect(d.text).toContain("> Hi\n>\n> See you");
  });

  it("uses Reply-To and keeps an existing Re:", () => {
    const d = replyDraft(conv(msg()), msg({ replyTo: "list@x.se", subject: "RE: Plan" }), me);
    expect(d.to).toBe("list@x.se");
    expect(d.subject).toBe("RE: Plan");
  });

  it("replying to my own mail goes to its recipients", () => {
    const d = replyDraft(conv(msg()), msg({ from: "Me <me@acme.example>", to: "bo@x.se", cc: "" }), me);
    expect(d.to).toBe("bo@x.se");
    expect(d.cc).toBe("");
  });
});

describe("forwardDraft", () => {
  it("carries the header block and the attachments", () => {
    const att = { messageId: "m1", attachmentId: "a1", filename: "plan.pdf", mimeType: "application/pdf", size: 10 };
    const d = forwardDraft(conv(msg()), msg({}, { attachments: [att] }));
    expect(d.subject).toBe("Fwd: Plan");
    expect(d.to).toBe("");
    expect(d.text).toContain("From: Anna <anna@x.se>");
    expect(d.attachments).toEqual([{ kind: "gmail", ...att }]);
  });
});

describe("render and isEmpty", () => {
  it("keeps a multi-line code block as one styled block", () => {
    const html = render("```ruby\ndef a\n  1\nend\n```");
    expect(html.match(/<pre /g)).toHaveLength(1);
    expect(html).toContain("background:#f4f4f5");
    expect(html).toContain("def a\n  1\nend");
  });
  it("turns Markdown into clean HTML", () => {
    const html = render("**hi** <script>alert(1)</script>");
    expect(html).toContain("<strong>hi</strong>");
    expect(html).not.toContain("script");
  });
  it("an untouched draft is empty, a saved one is not", () => {
    expect(isEmpty(newDraft("a"))).toBe(true);
    expect(isEmpty({ ...newDraft("a"), draftId: "r1" })).toBe(false);
  });
});

describe("quoteDate", () => {
  it("never says Today, since the mail is read later", () => {
    expect(quoteDate(Date.now())).not.toContain("Today");
    expect(quoteDate(new Date(2026, 11, 17, 11, 45).getTime())).toBe("Thu, 17 Dec 2026 at 11:45");
  });
});
