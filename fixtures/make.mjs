// Made-up mail for both apps' tests and screenshots, in the shape Gmail's
// threads.get (format=full) answers with. Edit the mail here, then run
// `node fixtures/make.mjs` to rewrite fixtures/threads/*.json.
import { writeFileSync } from "node:fs";

const b64 = (s, enc = "utf8") => Buffer.from(s, enc).toString("base64url");
const headers = (o) => Object.entries(o).map(([name, value]) => ({ name, value }));
const text = (type, body, enc = "utf8", charset = "utf-8") => ({
  mimeType: type, filename: "", headers: headers({ "Content-Type": `${type}; charset="${charset}"` }),
  body: { size: Buffer.from(body, enc).length, data: b64(body, enc) },
});
const file = (filename, mimeType, size, attachmentId) => ({
  mimeType, filename, headers: headers({ "Content-Disposition": `attachment; filename="${filename}"` }),
  body: { size, attachmentId },
});
const message = (id, labelIds, date, snippet, head, payload) => ({
  id, labelIds, snippet, internalDate: String(Date.parse(date)), historyId: "100",
  payload: { filename: "", ...payload, headers: [...headers(head), ...(payload.headers ?? [])] },
});
const save = (id, messages) =>
  writeFileSync(new URL(`threads/${id}.json`, import.meta.url),
    JSON.stringify({ id, historyId: "100", messages: messages.map((m) => ({ ...m, threadId: id })) }, null, 2) + "\n");

const anna = '"Anna Lind" <Anna@acme.example>';
const bo = '"Ek, Bo" <bo@acme.example>';
const me = "me@acme.example";
const pass = "mx.google.com; dkim=pass header.i=@acme.example; spf=pass; dmarc=pass header.from=acme.example";

save("planning", [
  message("p1", ["INBOX"], "2026-12-16T09:12:00Z", "Kicking off Q1 planning. Draft agenda attached, comments welcome.",
    { From: anna, To: `${me}, ${bo}`, Subject: "Q1 planning: agenda and owners", "Authentication-Results": pass },
    text("text/plain", "Kicking off Q1 planning. Draft agenda attached, comments welcome.\n\nAnna")),
  message("p2", ["INBOX"], "2026-12-18T05:04:00Z", "Looks good. I&#39;d move the budget review to day two.",
    { From: bo, To: anna, Cc: me, Subject: "Re: Q1 planning: agenda and owners" },
    text("text/plain", "Looks good. I'd move the budget review to day two.\n\nBo på räksmörgåskontoret", "latin1", "iso-8859-1")),
  message("p3", ["INBOX", "UNREAD"], "2026-12-18T10:46:00Z", "First draft of the agenda is in, with Bo’s change.",
    { From: anna, To: me, Subject: "Re: Q1 planning: agenda and owners" },
    { mimeType: "multipart/mixed", body: { size: 0 }, parts: [
      text("text/plain", "First draft of the agenda is in, with Bo’s change.\n\nCan you take the hiring part? Half an hour is plenty: where we are, the two open roles, and what we need from everyone.\n\nThe venue is booked for the 14th: https://venue.example/lofthouse. Coffee from 8:30.\n\nAnna"),
      file("q1-agenda.pdf", "application/pdf", 184320, "att-agenda"),
      file("hiring-plan.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", 41984, "att-hiring"),
    ] }),
  message("p4", ["DRAFT"], "2026-12-18T11:00:00Z", "Sure, I can",
    { From: me, To: anna, Subject: "Re: Q1 planning: agenda and owners" }, text("text/plain", "Sure, I can")),
]);

// A newsletter with everything loft must defuse: a script, a handler, a form,
// a javascript: link and a tracking pixel. Its table is wider than a phone,
// and it has dark-mode styles that don't belong on a light card.
const orange = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8v5ThPwAG7wKklwQ/bwAAAABJRU5ErkJggg==";
const html = `<html><head><style>
.lead{color:#205030} @media (prefers-color-scheme: dark){ .lead{color:#ffffff !important} }
</style><script>document.title = "pwned"</script></head>
<body onload="steal()"><table width="600" cellpadding="0" cellspacing="0" align="center" bgcolor="#ffffff"><tr><td style="padding:24px">
<img src="cid:logo@rail.example" width="120" height="40" alt="Nord Rail">
<h1 onclick="steal()">Night trains are back</h1>
<p class="lead">Stockholm to Berlin, every evening from 10 January. Book before the 31st for the early price.</p>
<table width="552"><tr><td width="276" bgcolor="#eeeeee" style="padding:12px">Couchette<br><b>590 kr</b></td><td width="276" bgcolor="#dddddd" style="padding:12px">Sleeper<br><b>1 190 kr</b></td></tr></table>
<p><a href="https://rail.example/book">Book a berth</a> · <a href="javascript:alert(1)">Unsafe</a></p>
<form action="https://evil.example"><input name="password"></form>
<img src="https://track.example/p.gif" width="1" height="1">
</td></tr></table></body></html>`;

save("newsletter", [
  message("n1", ["INBOX", "UNREAD"], "2026-12-17T15:20:00Z", "Stockholm to Berlin, every evening from 10 January.",
    { From: "Nord Rail <news@rail.example>", To: me, Subject: "Night trains are back",
      "Authentication-Results": "mx.google.com; dkim=fail; spf=pass; dmarc=fail (p=NONE) header.from=rail.example" },
    { mimeType: "multipart/related", body: { size: 0 }, parts: [
      { mimeType: "multipart/alternative", filename: "", headers: [], body: { size: 0 }, parts: [
        text("text/plain", "Night trains are back"), text("text/html", html) ] },
      { mimeType: "image/png", filename: "", headers: headers({ "Content-ID": "<logo@rail.example>" }),
        body: { size: 70, attachmentId: "att-logo", data: Buffer.from(orange, "base64").toString("base64url") } },
    ] }),
]);
