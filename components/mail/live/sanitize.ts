// HTML email sanitizer (see safe-html.tsx for how the result is displayed).
//
// Links and remote images in mail from outside Mac Tidar are off until the reader chooses to show
// them: a link is the main way phishing mail works, and a remote image tells the sender when the
// mail was opened. When links are shown, each one carries its real destination (shown on hover),
// and a link whose text names a different site than it really goes to is flagged.
import DOMPurify from "dompurify";

export interface SanitizeOptions {
  /** Make links clickable. Off: links show as plain text. */
  links?: boolean;
  /** Load remote images (https only). Off: they're dropped, so the sender can't tell the mail was opened. */
  images?: boolean;
}
export interface SanitizedEmail {
  html: string;
  /** Remote images not loaded (0 when images are shown). */
  blockedImages: number;
  /** Links in the email (http, https and mailto), shown or not. */
  links: number;
  /** Links whose text names a different site than where they really go. */
  suspiciousLinks: number;
}

/** The host a URL really goes to, or null for mailto: and anything unparseable. */
export function linkHost(href: string): string | null {
  try { const u = new URL(href); return /^https?:$/.test(u.protocol) ? u.hostname.toLowerCase().replace(/^www\./, "") : null; } catch { return null; }
}

/** The site a link's visible text claims, when it reads like an address ("paypal.com", "https://bank.example/login"). */
export function claimedHost(text: string): string | null {
  const t = text.trim().toLowerCase();
  const m = /^(?:https?:\/\/)?(?:www\.)?((?:[a-z0-9-]+\.)+[a-z]{2,})(?:[/:?#]\S*)?$/.exec(t);
  return m ? m[1]! : null;
}

/** True when the text claims one site and the link goes to another (subdomains of the claimed site are fine). */
export function isMismatched(text: string, href: string): boolean {
  const claimed = claimedHost(text), real = linkHost(href);
  if (!claimed || !real) return false;
  return !(real === claimed || real.endsWith(`.${claimed}`));
}

/** CSS that can load something. Any backslash counts: escapes can spell every one of these another way. */
const loadingCss = /url\s*\(|image-set\s*\(|image\s*\(|cross-fade\s*\(|src\s*\(|expression|@import|\\/i;

/**
 * Content-Security-Policy for the frame that shows an email: a second lock, enforced by the browser,
 * in case something gets past the sanitizer. Inline (cid) pictures are blob: URLs.
 */
export function framePolicy(images: boolean): string {
  return `default-src 'none'; style-src 'unsafe-inline'; img-src data: blob:${images ? " https:" : ""}`;
}

export function sanitizeEmailHtml(html: string, inlineImages: Record<string, string>, opts: SanitizeOptions = {}): SanitizedEmail {
  let blockedImages = 0, links = 0, suspiciousLinks = 0;
  const purify = DOMPurify();
  // DOMPurify returns input unchanged when it can't run; never let that through.
  if (!purify.isSupported) {
    const escaped = html.replace(/[&<>"']/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]!);
    return { html: `<pre>${escaped}</pre>`, blockedImages: 0, links: 0, suspiciousLinks: 0 };
  }
  // Decide about images and backgrounds before DOMPurify validates attributes, and only
  // insert our own blob: URLs afterwards (DOMPurify would otherwise reject the scheme).
  const inline = new WeakMap<Element, string>();
  // <style> blocks stay when images are shown (framePolicy still limits what they load), so newsletters keep their layout.
  purify.addHook("uponSanitizeElement", node => {
    if (node.nodeName !== "STYLE" || opts.images || !loadingCss.test(node.textContent ?? "")) return;
    blockedImages++;
    node.parentNode?.removeChild(node);
  });
  purify.addHook("beforeSanitizeAttributes", node => {
    if (!(node instanceof Element)) return;
    if (node.nodeName === "IMG" && node.hasAttribute("src")) {
      const src = (node.getAttribute("src") ?? "").trim();
      const cid = /^cid:(.+)$/i.exec(src)?.[1]?.replace(/^<|>$/g, "");
      if (cid && inlineImages[cid]) inline.set(node, inlineImages[cid]!);
      const embedded = /^data:image\/(png|jpe?g|gif|webp);base64,/i.test(src);
      // Shown images load over https only; plain http would leak the mail's contents on the way.
      const allowedRemote = opts.images && /^https:\/\//i.test(src);
      if (!embedded && !allowedRemote) {
        if (!(cid && inlineImages[cid])) blockedImages++;
        node.removeAttribute("src");
      }
    }
    if (node.hasAttribute("background")) { blockedImages++; node.removeAttribute("background"); }
    if (loadingCss.test(node.getAttribute("style") ?? "")) { blockedImages++; node.removeAttribute("style"); }
  });
  purify.addHook("afterSanitizeAttributes", node => {
    if (node instanceof Element && inline.has(node)) node.setAttribute("src", inline.get(node)!);
    if (node.nodeName !== "A") return;
    const href = (node.getAttribute("href") ?? "").trim();
    if (!/^(https?:|mailto:)/i.test(href)) { node.removeAttribute("href"); return; }
    links++;
    const suspicious = isMismatched(node.textContent ?? "", href);
    if (suspicious) suspiciousLinks++;
    if (!opts.links) {
      // Off: the link becomes plain text; hovering still says where it would go.
      node.removeAttribute("href");
      node.setAttribute("title", `Link hidden: ${href}`);
      node.setAttribute("data-mt-link", "off");
      return;
    }
    node.setAttribute("target", "_blank");
    node.setAttribute("rel", "noopener noreferrer");
    node.setAttribute("title", suspicious ? `Careful: this link goes to ${linkHost(href)}, not ${claimedHost(node.textContent ?? "")}. ${href}` : href);
    if (suspicious) node.setAttribute("data-mt-link", "suspicious");
  });
  const clean = purify.sanitize(html, {
    WHOLE_DOCUMENT: false,
    FORBID_TAGS: ["script", "iframe", "frame", "frameset", "object", "embed", "form", "input", "button", "textarea", "select", "option", "link", "meta", "base", "svg", "math", "video", "audio", "source", "track", "portal"],
    FORBID_ATTR: ["srcset", "action", "formaction", "ping", "poster"],
    ALLOW_DATA_ATTR: false,
  });
  return { html: clean, blockedImages: opts.images ? 0 : blockedImages, links, suspiciousLinks };
}

/** Plain-text mail split into text and links, so links can be shown (or not) under the same rules. */
export function splitTextLinks(text: string): ({ text: string } | { href: string; text: string })[] {
  const out: ({ text: string } | { href: string; text: string })[] = [];
  const re = /\bhttps?:\/\/[^\s<>"')\]]+[^\s<>"')\].,;:!?]/gi;
  let last = 0;
  for (const m of text.matchAll(re)) {
    if (m.index! > last) out.push({ text: text.slice(last, m.index) });
    out.push({ href: m[0], text: m[0] });
    last = m.index! + m[0].length;
  }
  if (last < text.length) out.push({ text: text.slice(last) });
  return out;
}
