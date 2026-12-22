// Turning a mail body into something safe to show.
//
// HTML mail goes into an iframe that may not run scripts. It is sanitised
// first, and carries its own Content-Security-Policy: with images off,
// nothing can be fetched from the internet, so tracking pixels, remote CSS
// backgrounds and web fonts all stay quiet.
import DOMPurify from "dompurify";

/** Query parameters that only say who clicked from which mail. Names are lowercase; `utm_` is a prefix. */
const TRACKING_PARAMS = new Set([
  "fbclid", "gclid", "gbraid", "wbraid", "dclid", "msclkid", "yclid", "twclid", "ttclid", "li_fat_id",
  "mc_eid", "mc_cid", "_hsenc", "_hsmi", "__hssc", "__hstc", "__hsfp", "hsctatracking", "igshid", "mkt_tok",
  "vero_id", "vero_conv", "oly_enc_id", "oly_anon_id", "_ga", "_gl", "s_cid", "ck_subscriber_id",
]);

/** Hosts, and where given a path start, that exist to count opens. */
const TRACKER_HOSTS: [host: string, path: string][] = [
  ["list-manage.com", "/track/open"],
  ["mandrillapp.com", "/track/open"],
  ["sendgrid.net", "/wf/open"],
  ["hubspotemail.net", "/e2t/o"],
  ["facebook.com", "/tr"],
  ["google-analytics.com", ""],
  ["doubleclick.net", ""],
  ["bat.bing.com", ""],
  ["mailtrack.io", ""],
  ["mailstat.us", ""],
  ["getnotify.com", ""],
  ["emltrk.com", ""],
  ["readnotify.com", ""],
  ["bananatag.com", ""],
  ["yesware.com", ""],
];

function isTrackingParam(name: string): boolean {
  const n = name.toLowerCase();
  return n.startsWith("utm_") || TRACKING_PARAMS.has(n);
}

/** The link without tracking parameters. Everything else, byte for byte, stays. */
export function cleanUrl(url: string): string {
  if (!/^https?:/i.test(url.trim())) return url;
  const q = url.indexOf("?");
  if (q < 0) return url;
  const hash = url.indexOf("#");
  if (hash >= 0 && hash < q) return url;
  const end = hash < 0 ? url.length : hash;
  const kept = url.slice(q + 1, end).split("&").filter((p) => p && !isTrackingParam(p.split("=")[0]));
  const query = kept.length ? `?${kept.join("&")}` : "";
  return url.slice(0, q) + query + url.slice(end);
}

function dimension(v: string | null | undefined): number | null {
  const m = v?.match(/^\s*(\d+(?:\.\d+)?)\s*(?:px)?\s*$/i);
  return m ? Number(m[1]) : null;
}

function styleValue(style: string, prop: string): string | null {
  const m = style.match(new RegExp(`(?:^|;)\\s*${prop}\\s*:\\s*([^;]+)`, "i"));
  return m ? m[1].trim() : null;
}

/** A remote image that is there to be counted: tiny, hidden, or from a tracking host. */
export function isTrackerImage(img: Element): boolean {
  const src = img.getAttribute("src") ?? "";
  if (!/^\s*https?:/i.test(src)) return false;
  const style = img.getAttribute("style") ?? "";
  if (img.hasAttribute("hidden")) return true;
  if (/^none$/i.test(styleValue(style, "display") ?? "") || /^hidden$/i.test(styleValue(style, "visibility") ?? "")) return true;
  const w = dimension(styleValue(style, "width")) ?? dimension(img.getAttribute("width"));
  const h = dimension(styleValue(style, "height")) ?? dimension(img.getAttribute("height"));
  if (w === 0 || h === 0 || (w !== null && h !== null && w <= 1 && h <= 1)) return true;
  try {
    const u = new URL(src.trim());
    return TRACKER_HOSTS.some(
      ([host, path]) =>
        (u.hostname === host || u.hostname.endsWith(`.${host}`)) &&
        (path === "" || u.pathname === path || u.pathname.startsWith(`${path}/`) || u.pathname.startsWith(`${path}.`)),
    );
  } catch {
    return false;
  }
}

/** HTML for the iframe's srcdoc. */
export function srcdoc(html: string, imagesOn: boolean): string {
  return prepareMail(html, imagesOn).doc;
}

/** The iframe's document, and how many trackers were left out of it: pixels removed, links cleaned. */
export function prepareMail(html: string, imagesOn: boolean): { doc: string; trackers: number } {
  let trackers = 0;
  const remote = imagesOn ? " https: http:" : "";
  const csp = [
    "default-src 'none'",
    "style-src 'unsafe-inline'",
    `img-src data:${remote}`,
    `font-src data:${remote}`,
  ].join("; ");
  const purify = DOMPurify();
  purify.addHook("afterSanitizeAttributes", (node) => {
    if (node.tagName === "IMG" && /^\s*https?:/i.test(node.getAttribute("src") ?? "")) {
      // Pixels go even when images are allowed. With images off the rest go
      // too, instead of showing broken ones; the CSP above would block them.
      if (isTrackerImage(node)) {
        trackers++;
        node.remove();
      } else if (!imagesOn) {
        node.remove();
      }
    } else if (node.tagName === "A" && node.hasAttribute("href")) {
      const href = node.getAttribute("href") ?? "";
      const cleaned = cleanUrl(href);
      if (cleaned !== href) {
        trackers++;
        node.setAttribute("href", cleaned);
      }
    }
  });
  const clean = purify.sanitize(html, {
    WHOLE_DOCUMENT: true,
    FORBID_TAGS: ["form", "input", "button", "textarea", "select", "meta", "link", "base"],
    FORBID_ATTR: ["srcset"],
  });
  const doc = `<!doctype html><html><head><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="${csp}">
<style>
  html { color-scheme: light !important; }
  body { margin: 0; padding: 16px; font: 14px/1.5 -apple-system, system-ui, sans-serif;
         color: #4c4f69; background: #eff1f5; overflow-wrap: anywhere; }
  img { max-width: 100%; height: auto; }
  a { color: #1e66f5; }
</style></head><body>${bodyOf(clean)}</body></html>`;
  return { doc, trackers };
}

/**
 * Mail is always shown on light paper, so its styles for dark mode must not
 * apply: the frame would match them whenever the system is dark, and turn the
 * mail's background black. Their media queries become ones that never match,
 * and those for light mode ones that always do.
 */
export function lightOnly(css: string): string {
  return css
    .replace(/\(\s*prefers-color-scheme\s*:\s*dark\s*\)/gi, "(max-width: 0)")
    .replace(/\(\s*prefers-color-scheme\s*:\s*light\s*\)/gi, "(min-width: 0)");
}

/** The inside of <body>, plus any <style> from <head>, of a whole document. */
function bodyOf(doc: string): string {
  const parsed = new DOMParser().parseFromString(doc, "text/html");
  for (const s of Array.from(parsed.querySelectorAll("style"))) {
    s.textContent = lightOnly(s.textContent ?? "");
    if (s.media) s.media = lightOnly(s.media);
  }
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
