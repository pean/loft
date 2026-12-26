import { describe, expect, it } from "vitest";
import sharedJson from "../fixtures/trackers.json";
import { cleanUrl, contrast, fileSize, fixContrast, isTrackerImage, lightOnly, linkify, openable, prepareMail } from "./mail";

const srcdoc = (html: string, imagesOn: boolean) => prepareMail(html, imagesOn).doc;
const shared = sharedJson as { links: { in: string; out: string }[]; pixels: { img: string; tracker: boolean }[] };

describe("srcdoc", () => {
  const mail = `<html><head><style>p{color:red}</style><script>alert(1)</script></head>
    <body><p onclick="steal()">Hi</p><img src="https://track.example/p.gif" width="300"><img src="data:image/png;base64,AA==">
    <a href="javascript:alert(1)">x</a><form action="https://evil.example"><input name="pw"></form></body></html>`;

  it("strips scripts, handlers, forms and javascript links", () => {
    const d = srcdoc(mail, true);
    expect(d).not.toMatch(/<script/i);
    expect(d).not.toMatch(/onclick/i);
    expect(d).not.toMatch(/javascript:/i);
    expect(d).not.toMatch(/<form|<input/i);
    expect(d).toContain("p{color:red}");
  });

  it("with images on, allows remote images", () => {
    const d = srcdoc(mail, true);
    expect(d).toContain("https://track.example/p.gif");
    expect(d).toContain("img-src data: https: http:");
  });

  it("with images off, removes remote images and blocks the rest by CSP", () => {
    const d = srcdoc(mail, false);
    expect(d).not.toContain("track.example");
    expect(d).toContain("data:image/png");
    expect(d).toMatch(/img-src data:;/);
    expect(d).toMatch(/font-src data:"/);
  });
});

describe("tracking", () => {
  it.each(shared.links)("cleans $in", ({ in: url, out }) => {
    expect(cleanUrl(url)).toBe(out);
  });

  it.each(shared.pixels)("recognises $img: $tracker", ({ img, tracker }) => {
    const el = new DOMParser().parseFromString(img, "text/html").querySelector("img")!;
    expect(isTrackerImage(el)).toBe(tracker);
  });

  const mail = `<p>Hi</p><img src="https://shop.example/hero.jpg" width="600">
    <img src="https://shop.example/p.gif" width="1" height="1">
    <a href="https://shop.example/a?utm_source=n&id=1">Sale</a>`;

  it("drops pixels even with images on, keeps pictures, cleans links and counts them", () => {
    const { doc, trackers } = prepareMail(mail, true);
    expect(doc).toContain("hero.jpg");
    expect(doc).not.toContain("p.gif");
    expect(doc).toContain('href="https://shop.example/a?id=1"');
    expect(trackers).toBe(2);
  });

  it("with images off, loads nothing and still counts the pixel", () => {
    const { doc, trackers } = prepareMail(mail, false);
    expect(doc).not.toContain("hero.jpg");
    expect(trackers).toBe(2);
  });

  it("counts nothing for a clean mail", () => {
    expect(prepareMail("<p>Hi</p>", true).trackers).toBe(0);
  });
});

describe("dark mode in mail", () => {
  it("never applies: dark styles can't match, light ones always do", () => {
    expect(lightOnly("@media (prefers-color-scheme: dark) and (min-width: 9px){a{}}")).toBe("@media (max-width: 0) and (min-width: 9px){a{}}");
    expect(lightOnly("@media ( Prefers-Color-Scheme:light ){a{}}")).toBe("@media (min-width: 0){a{}}");
  });

  it("is taken out of styles in the head, in the body and in media attributes", () => {
    const d = srcdoc(`<html><head><style>@media (prefers-color-scheme: dark){body{background:#000 !important}}</style>
      <style media="(prefers-color-scheme: dark)">p{color:#fff}</style></head>
      <body><style>@media screen and (prefers-color-scheme:dark){td{background:#111}}</style><p>Hi</p></body></html>`, true);
    expect(d).toContain("Hi");
    expect(d).toContain("background:#000");
    expect(d).not.toMatch(/prefers-color-scheme/i);
  });
});

describe("linkify", () => {
  it("finds links without trailing punctuation", () => {
    expect(linkify("See https://a.example/x?y=1. Thanks")).toEqual([
      { text: "See " },
      { link: "https://a.example/x?y=1" },
      { text: ". Thanks" },
    ]);
  });
});

describe("helpers", () => {
  it("opens only web and mail links", () => {
    expect(openable("https://a.example")).toBe(true);
    expect(openable("mailto:a@b.example")).toBe(true);
    expect(openable("javascript:alert(1)")).toBe(false);
    expect(openable("file:///etc/passwd")).toBe(false);
    expect(openable(null)).toBe(false);
  });

  it("formats sizes", () => {
    expect(fileSize(512)).toBe("512 B");
    expect(fileSize(2400)).toBe("2 KB");
    expect(fileSize(3 * 1024 * 1024)).toBe("3.0 MB");
  });
});

describe("fixContrast", () => {
  const load = (html: string) => {
    document.body.innerHTML = html;
    return document;
  };

  it("computes WCAG contrast", () => {
    expect(contrast([0, 0, 0, 1], [255, 255, 255, 1])).toBeCloseTo(21, 0);
  });

  it("darkens white text left on the paper", () => {
    const d = load('<p id="a" style="color:#ffffff">Hello</p>');
    fixContrast(d, false);
    expect(d.getElementById("a")!.style.color).toBe("rgb(76, 79, 105)");
  });

  it("leaves readable text alone", () => {
    const d = load('<p id="a" style="color:#000000">Hello</p>');
    fixContrast(d, false);
    expect(d.getElementById("a")!.style.color).toBe("rgb(0, 0, 0)");
  });
});
