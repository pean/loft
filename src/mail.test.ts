import { describe, expect, it } from "vitest";
import { fileSize, linkify, openable, srcdoc } from "./mail";

describe("srcdoc", () => {
  const mail = `<html><head><style>p{color:red}</style><script>alert(1)</script></head>
    <body><p onclick="steal()">Hi</p><img src="https://track.example/p.gif"><img src="data:image/png;base64,AA==">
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
