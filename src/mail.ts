// Turning a mail body into something safe to show.
//
// HTML mail goes into an iframe that may not run scripts. It is sanitised
// first, and carries its own Content-Security-Policy: with images off,
// nothing can be fetched from the internet, so tracking pixels, remote CSS
// backgrounds and web fonts all stay quiet.
import DOMPurify from "dompurify";

/** HTML for the iframe's srcdoc. */
export function srcdoc(html: string, imagesOn: boolean): string {
  const remote = imagesOn ? " https: http:" : "";
  const csp = [
    "default-src 'none'",
    "style-src 'unsafe-inline'",
    `img-src data:${remote}`,
    `font-src data:${remote}`,
  ].join("; ");
  const purify = DOMPurify();
  if (!imagesOn) {
    // Drop remote images instead of showing broken ones; the CSP above
    // would block them anyway.
    purify.addHook("afterSanitizeAttributes", (node) => {
      if (node.tagName === "IMG" && /^\s*https?:/i.test(node.getAttribute("src") ?? "")) {
        node.remove();
      }
    });
  }
  const clean = purify.sanitize(html, {
    WHOLE_DOCUMENT: true,
    FORBID_TAGS: ["form", "input", "button", "textarea", "select", "meta", "link", "base"],
    FORBID_ATTR: ["srcset"],
  });
  return `<!doctype html><html><head><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="${csp}">
<style>
  html { color-scheme: light; }
  body { margin: 0; padding: 16px; font: 14px/1.5 -apple-system, system-ui, sans-serif;
         color: #4c4f69; background: #eff1f5; overflow-wrap: anywhere; }
  img { max-width: 100%; height: auto; }
  a { color: #1e66f5; }
</style></head><body>${bodyOf(clean)}</body></html>`;
}

/** The inside of <body>, plus any <style> from <head>, of a whole document. */
function bodyOf(doc: string): string {
  const parsed = new DOMParser().parseFromString(doc, "text/html");
  const styles = Array.from(parsed.head.querySelectorAll("style")).map((s) => s.outerHTML).join("");
  return styles + parsed.body.innerHTML;
}

export type TextPiece = { text: string } | { link: string };

/** Plain text split into text and links, for clickable URLs. */
export function linkify(s: string): TextPiece[] {
  const out: TextPiece[] = [];
  const re = /\bhttps?:\/\/[^\s<>"')\]]+[^\s<>"')\].,;:!?]/gi;
  let last = 0;
  for (const m of s.matchAll(re)) {
    if (m.index > last) out.push({ text: s.slice(last, m.index) });
    out.push({ link: m[0] });
    last = m.index + m[0].length;
  }
  if (last < s.length) out.push({ text: s.slice(last) });
  return out;
}

/** A link loft is willing to hand to the browser or mail app. */
export function openable(href: string | null): href is string {
  return !!href && /^(https?:|mailto:)/i.test(href.trim());
}

/** 1536 → "1.5 KB". */
export function fileSize(n: number): string {
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${Math.round(n / 1024)} KB`;
  return `${(n / 1024 / 1024).toFixed(1)} MB`;
}

/** "Dec 15, 16:20", or "Today, 10:42". */
export function messageDate(ms: number, now = new Date()): string {
  const d = new Date(ms);
  const time = d.toLocaleTimeString("en-GB", { hour: "2-digit", minute: "2-digit" });
  if (d.toDateString() === now.toDateString()) return `Today, ${time}`;
  const opts: Intl.DateTimeFormatOptions = { month: "short", day: "numeric" };
  if (d.getFullYear() !== now.getFullYear()) opts.year = "numeric";
  return `${d.toLocaleDateString("en-US", opts)}, ${time}`;
}
