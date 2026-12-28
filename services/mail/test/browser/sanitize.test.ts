// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import { claimedHost, framePolicy, isMismatched, sanitizeEmailHtml, splitTextLinks } from "../../../../components/mail/live/sanitize";

const clean = (html: string, inline: Record<string, string> = {}) => sanitizeEmailHtml(html, inline);

describe("HTML email sanitizer", () => {
  it("removes scripts, event handlers and javascript: links", () => {
    const { html } = clean(`<p onclick="steal()">Hi</p><script>steal()</script><img src=x onerror="steal()"><a href="javascript:steal()">x</a><a href="  JaVaScRiPt:steal()">y</a>`);
    expect(html).not.toMatch(/script|onclick|onerror|javascript/i);
    expect(html).toContain("Hi");
  });
  it("removes frames, forms, plugins, SVG, base and meta refresh", () => {
    const { html } = clean(`<iframe src="https://x"></iframe><form action="https://x"><input name=p></form><object data=x></object><embed src=x><svg onload=alert(1)><script>1</script></svg><base href="https://evil"><meta http-equiv="refresh" content="0;url=https://evil">ok`);
    expect(html).not.toMatch(/iframe|form|input|object|embed|svg|base|meta|evil/i);
    expect(html).toContain("ok");
  });
  it("blocks remote images and tracking backgrounds, and counts them", () => {
    const r = clean(`<img src="https://tracker.example/p.gif"><img src="//t.example/x"><table><tr><td background="https://t.example/b.png">c</td></tr></table><div style="background:url(https://t.example/c.png)">x</div>`);
    expect(r.html).not.toMatch(/tracker|t\.example/);
    expect(r.blockedImages).toBe(4);
  });
  it("shows decrypted inline images and small embedded images", () => {
    const r = clean(`<img src="cid:logo123"><img src="data:image/png;base64,iVBORw0KGgo=">`, { logo123: "blob:https://mail.mactidar.com/abc" });
    expect(r.html).toContain('src="blob:https://mail.mactidar.com/abc"');
    expect(r.html).toContain("data:image/png;base64");
    expect(r.blockedImages).toBe(0);
  });
  it("opens shown links in a new tab without a referrer, with the real destination on hover", () => {
    const { html } = sanitizeEmailHtml(`<a href="https://mactidar.com">site</a><a href="mailto:a@b.com">mail</a>`, {}, { links: true });
    expect(html).toMatch(/<a href="https:\/\/mactidar\.com" target="_blank" rel="noopener noreferrer" title="https:\/\/mactidar\.com">/);
    expect(html).toMatch(/href="mailto:a@b\.com" target="_blank"/);
  });
});

describe("links and images are off until shown", () => {
  const mail = `<p>Your order <a href="https://shop.example/track?id=1">track it</a> or <a href="mailto:help@shop.example">ask</a></p><img src="https://cdn.shop.example/banner.png">`;
  it("turns links into plain text by default, keeping where they'd go on hover, and counts them", () => {
    const r = clean(mail);
    expect(r.html).not.toMatch(/href=/);
    expect(r.html).toContain('title="Link hidden: https://shop.example/track?id=1"');
    expect(r.html).toContain("track it");
    expect(r).toMatchObject({ links: 2, blockedImages: 1 });
  });
  it("shows links and https images when chosen, never plain-http images", () => {
    const r = sanitizeEmailHtml(`${mail}<img src="http://plain.example/x.png">`, {}, { links: true, images: true });
    expect(r.html).toContain('href="https://shop.example/track?id=1"');
    expect(r.html).toContain('src="https://cdn.shop.example/banner.png"');
    expect(r.html).not.toContain("plain.example");
  });
  it("flags a link whose text names another site, but not subdomains or ordinary words", () => {
    const r = sanitizeEmailHtml(`<a href="https://evil.example/login">paypal.com</a><a href="https://login.paypal.com/x">paypal.com</a><a href="https://shop.example">Click here</a>`, {}, { links: true });
    expect(r.suspiciousLinks).toBe(1);
    expect(r.html).toMatch(/<a href="https:\/\/evil\.example\/login"[^>]*data-mt-link="suspicious"/);
    expect(r.html).toContain("goes to evil.example, not paypal.com");
  });
  it("finds links in plain-text mail without swallowing trailing punctuation", () => {
    expect(splitTextLinks("See https://a.example/x?y=1. Then https://b.example!")).toEqual([
      { text: "See " }, { href: "https://a.example/x?y=1", text: "https://a.example/x?y=1" }, { text: ". Then " }, { href: "https://b.example", text: "https://b.example" }, { text: "!" }]);
  });
  it("knows which site an address-looking text claims", () => {
    expect(claimedHost("https://www.PayPal.com/signin")).toBe("paypal.com");
    expect(claimedHost("Click here")).toBeNull();
    expect(isMismatched("paypal.com", "https://paypal.com.evil.example/")).toBe(true);
    expect(isMismatched("paypal.com", "mailto:x@paypal.com")).toBe(false);
  });
});

describe("CSS can't load anything remote while images are off", () => {
  const styles: [string, string][] = [
    ["an escaped url()", String.raw`background:\75rl(https://t.example/x)`],
    ["a six-digit escape", String.raw`background:\000075 rl(https://t.example/x)`],
    ["an escaped address inside url()", String.raw`background:url(\68ttps://t.example/x)`],
    ["image-set()", `background-image:image-set('https://t.example/x' 1x)`],
    ["-webkit-image-set()", `background-image:-webkit-image-set('https://t.example/x' 1x)`],
    ["image()", `background-image:image('https://t.example/x')`],
    ["cross-fade()", `background-image:cross-fade('https://t.example/x', white)`],
    ["src()", `background-image:src('https://t.example/x')`],
    ["a comment before the address", `background-image:image-set(/**/'https://t.example/x' 1x)`],
    ["a comment between properties", `color:red;/* url */background:URL( 'https://t.example/x')`],
  ];
  it.each(styles)("drops a style attribute with %s", (_name, style) => {
    const r = clean(`<div style="${style}">x</div>`);
    expect(r.html).toBe("<div>x</div>");
    expect(r.blockedImages).toBe(1);
  });
  it.each(styles)("drops a <style> block with %s", (_name, style) => {
    const r = clean(`<p>x</p><style>p{${style}}</style>`);
    expect(r.html).toBe("<p>x</p>");
    expect(r.blockedImages).toBe(1);
  });
  it("drops a <style> block with @import", () => {
    expect(clean(`<p>x</p><style>@import "https://t.example/x.css";</style>`).html).toBe("<p>x</p>");
  });
  it("keeps ordinary styles", () => {
    const mail = `<p style="color: red; background: #fff">x</p><style>p{margin:0}</style>`;
    expect(clean(mail)).toMatchObject({ html: mail, blockedImages: 0 });
  });
  it("keeps a <style> block's backgrounds once images are shown", () => {
    const mail = `<p>x</p><style>p{background:url(https://cdn.shop.example/b.png)}</style>`;
    expect(sanitizeEmailHtml(mail, {}, { images: true }).html).toBe(mail);
  });
});

describe("the email frame's own policy", () => {
  it("allows only embedded and decrypted pictures until images are shown", () => {
    expect(framePolicy(false)).toBe("default-src 'none'; style-src 'unsafe-inline'; img-src data: blob:");
    expect(framePolicy(true)).toBe("default-src 'none'; style-src 'unsafe-inline'; img-src data: blob: https:");
  });
});

describe("fail-closed", () => {
  it("escapes everything if DOMPurify can't run", async () => {
    const { vi } = await import("vitest");
    vi.resetModules();
    vi.doMock("dompurify", () => ({ default: () => ({ isSupported: false }) }));
    const { sanitizeEmailHtml: fresh } = await import("../../../../components/mail/live/sanitize");
    const r = fresh(`<img src=x onerror=alert(1)>`, {});
    expect(r.html).toBe("<pre>&lt;img src=x onerror=alert(1)&gt;</pre>");
    vi.doUnmock("dompurify");
  });
});
