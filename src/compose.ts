// Starting points for the composer: new mail, reply to all, forward. Pure,
// so the rules are easy to test.
import { marked } from "marked";
import DOMPurify from "dompurify";
import type { Conversation, Draft, Message } from "./api";
/** A date that still reads right once the mail is sent: "Wed, 17 Dec 2026 at 11:45". */
export function quoteDate(ms: number): string {
  const d = new Date(ms);
  const day = d.toLocaleDateString("en-GB", { weekday: "short", day: "numeric", month: "short", year: "numeric" });
  const time = d.toLocaleTimeString("en-GB", { hour: "2-digit", minute: "2-digit" });
  return `${day} at ${time}`;
}

export function newDraft(account: string): Draft {
  return { account, draftId: null, threadId: null, to: "", cc: "", subject: "", text: "", html: "",
    inReplyTo: "", references: "", attachments: [] };
}

/** Splits an address list on commas and semicolons outside quotes and <>. */
export function splitAddresses(list: string): string[] {
  const out: string[] = [];
  let cur = "";
  let quoted = false;
  let angle = false;
  for (const c of list) {
    if (c === '"') quoted = !quoted;
    else if (c === "<") angle = true;
    else if (c === ">") angle = false;
    else if ((c === "," || c === ";") && !quoted && !angle) {
      if (cur.trim()) out.push(cur.trim());
      cur = "";
      continue;
    }
    cur += c;
  }
  if (cur.trim()) out.push(cur.trim());
  return out;
}

export function addressOf(a: string): string {
  const m = a.match(/<([^>]+)>/);
  return (m ? m[1] : a).trim().toLowerCase();
}

function prefixed(subject: string, prefix: "Re" | "Fwd"): string {
  const re = prefix === "Re" ? /^\s*re\s*:/i : /^\s*(fwd?|vb)\s*:/i;
  return re.test(subject) ? subject : `${prefix}: ${subject}`;
}

/** The text of a message, for quoting. */
export function plainText(m: Message): string {
  if (m.text) return m.text.trim();
  if (m.html) {
    const doc = new DOMParser().parseFromString(m.html.replace(/<br\s*\/?>/gi, "\n").replace(/<\/(p|div|tr|li|h\d)>/gi, "$&\n"), "text/html");
    return (doc.body.textContent ?? "").replace(/\n{3,}/g, "\n\n").trim();
  }
  return m.snippet;
}

const quote = (s: string) => s.split("\n").map((l) => (l ? `> ${l}` : ">")).join("\n");

/** Reply to everyone: the sender (or Reply-To) on To, everyone else on Cc, never you. */
export function replyDraft(c: Conversation, m: Message, me: string[]): Draft {
  const mine = new Set(me.map((e) => e.toLowerCase()));
  const fromMe = mine.has(addressOf(m.reply.from));
  const to = fromMe ? splitAddresses(m.reply.to) : splitAddresses(m.reply.replyTo || m.reply.from);
  const seen = new Set([...to.map(addressOf), ...mine]);
  const cc: string[] = [];
  for (const a of [...(fromMe ? [] : splitAddresses(m.reply.to)), ...splitAddresses(m.reply.cc)]) {
    const e = addressOf(a);
    if (!seen.has(e)) {
      seen.add(e);
      cc.push(a);
    }
  }
  return {
    ...newDraft(c.account),
    threadId: c.id,
    to: to.filter((a) => !mine.has(addressOf(a)) || fromMe).join(", "),
    cc: cc.join(", "),
    subject: prefixed(m.reply.subject || c.subject, "Re"),
    text: `\n\nOn ${quoteDate(m.date)}, ${m.from} wrote:\n${quote(plainText(m))}\n`,
    inReplyTo: m.reply.messageId,
    // the backend adds In-Reply-To to References
    references: m.reply.references,
  };
}

export function forwardDraft(c: Conversation, m: Message): Draft {
  const head = [
    "---------- Forwarded message ----------",
    `From: ${m.reply.from}`,
    `Date: ${quoteDate(m.date)}`,
    `Subject: ${m.reply.subject || c.subject}`,
    `To: ${m.reply.to}`,
    ...(m.reply.cc ? [`Cc: ${m.reply.cc}`] : []),
  ].join("\n");
  return {
    ...newDraft(c.account),
    subject: prefixed(m.reply.subject || c.subject, "Fwd"),
    text: `\n\n${head}\n\n${plainText(m)}\n`,
    attachments: m.attachments.map((a) => ({ kind: "gmail" as const, ...a })),
  };
}

/** Mail clients ignore stylesheets, so a code block carries its look with it. */
export const PRE_STYLE =
  "margin:8px 0;padding:10px 12px;background:#f4f4f5;color:#1f2328;border-radius:6px;overflow-x:auto;font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;font-size:13px;line-height:1.45";

/** Markdown to the HTML that is sent, and shown in Preview. */
export function render(markdown: string): string {
  const html = marked.parse(markdown, { async: false, gfm: true, breaks: true }) as string;
  return DOMPurify.sanitize(html).replaceAll("<pre>", `<pre style="${PRE_STYLE}">`);
}

/** Nothing worth keeping in Drafts. */
export function isEmpty(d: Draft): boolean {
  return !d.draftId && !d.to.trim() && !d.cc.trim() && !d.subject.trim() && !d.text.trim() && d.attachments.length === 0;
}
