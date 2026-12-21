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

type Rgba = [number, number, number, number];

function parseColor(c: string): Rgba | null {
  const m = c.match(/^rgba?\(\s*([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)(?:\s*[,/]\s*([\d.]+%?))?\s*\)$/);
  if (!m) return null;
  const a = m[4] === undefined ? 1 : m[4].endsWith("%") ? parseFloat(m[4]) / 100 : parseFloat(m[4]);
  return [Number(m[1]), Number(m[2]), Number(m[3]), a];
}

function luminance([r, g, b]: Rgba): number {
  const lin = (v: number) => {
    const x = v / 255;
    return x <= 0.03928 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4;
  };
  return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b);
}

/** WCAG contrast ratio between two opaque colours, 1 to 21. */
export function contrast(a: Rgba, b: Rgba): number {
  const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x);
  return (hi + 0.05) / (lo + 0.05);
}

const INK: Rgba = [0x4c, 0x4f, 0x69, 1];
const PAPER: Rgba = [0xef, 0xf1, 0xf5, 1];

/**
 * Text the sender made light for a dark background that never arrived
 * (blocked image, stripped style) is unreadable on our paper. Give such text
 * ink or white, whichever reads better on the background it really sits on.
 */
export function fixContrast(d: Document, imagesOn: boolean): void {
  const win = d.defaultView;
  if (!win || !d.body) return;
  const bgOf = (el: Element): Rgba | "image" => {
    for (let n: Element | null = el; n; n = n.parentElement) {
      const cs = win.getComputedStyle(n);
      if (imagesOn && cs.backgroundImage && cs.backgroundImage !== "none") return "image";
      const bg = parseColor(cs.backgroundColor);
      if (bg && bg[3] > 0.5) return bg;
    }
    return PAPER;
  };
  for (const el of Array.from(d.body.querySelectorAll("*"))) {
    const hasText = Array.from(el.childNodes).some((n) => n.nodeType === 3 && n.textContent?.trim());
    if (!hasText) continue;
    const fg = parseColor(win.getComputedStyle(el).color);
    const bg = bgOf(el);
    if (!fg || bg === "image" || contrast(fg, bg) >= 3) continue;
    const best = contrast(INK, bg) >= contrast([255, 255, 255, 1], bg) ? "#4c4f69" : "#ffffff";
    (el as HTMLElement).style?.setProperty("color", best, "important");
  }
}
