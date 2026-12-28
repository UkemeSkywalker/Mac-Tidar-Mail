"use client";

// Displays an HTML email safely:
// 1. DOMPurify removes scripts, event handlers, forms, frames, plugins and SVG.
// 2. Links and remote images are off until the reader shows them (or trusts the sender), so
//    phishing links don't work by accident and senders can't tell when mail is opened.
// 3. A shown link whose text names a different site than where it goes asks before opening.
// 4. The result renders in a sandboxed iframe without allow-scripts, so even a sanitizer
//    bypass can't run code. allow-same-origin lets us measure the content height and catch
//    clicks on flagged links; the email itself still can't run anything.
// 5. The iframe has its own Content-Security-Policy: no remote images until the reader shows them,
//    and nothing else remote ever, even if the sanitizer misses a way to ask for it.
import { useEffect, useMemo, useRef, useState } from "react";
import { Icon } from "../ui";
import { framePolicy, linkHost, sanitizeEmailHtml, splitTextLinks } from "./sanitize";

const FRAME_STYLE = `<style>html,body{margin:0;padding:0;background:#fff;color:#1f2328;font:14px/1.6 -apple-system,BlinkMacSystemFont,"Segoe UI",Inter,Roboto,sans-serif;word-wrap:break-word;overflow-wrap:anywhere}img{max-width:100%;height:auto}table{max-width:100%}a{color:#1a5fb4}a[data-mt-link=off]{color:inherit;text-decoration:underline dotted;cursor:help}a[data-mt-link=suspicious]{color:#b3261e}pre{white-space:pre-wrap}</style>`;

/** What the reader has chosen for one email, and how to change it. */
export interface Exposure {
  links: boolean; images: boolean;
  showLinks: () => void; showImages: () => void;
  /** Trust the sender: links and images always shown for their mail. Absent for mail with no trustable sender. */
  alwaysForSender?: () => void;
  /** The sender's address, for the notice ("Always for news@shop.example"). */
  sender: string;
}

/** Opens a flagged link only after the reader has seen where it really goes. */
export function confirmSuspicious(href: string): boolean {
  return window.confirm(`This link doesn’t go where its text says.\n\nIt really goes to: ${linkHost(href) ?? href}\n\n${href}\n\nOpen it anyway?`);
}

/** The bar above an email whose links or images are hidden. */
function ExposureBar({ links, images, suspicious, e }: { links: number; images: number; suspicious: number; e: Exposure }) {
  const parts = [links && !e.links ? `${links} link${links > 1 ? "s" : ""}` : "", images && !e.images ? `${images} image${images > 1 ? "s" : ""}` : ""].filter(Boolean);
  if (!parts.length && !(e.links && suspicious)) return null;
  const btn = "px-2.5 py-1 rounded-m-lg t-label-md font-semibold bg-m-card border border-m-line hover:bg-m-mid text-m-text";
  return (
    <div className="flex flex-wrap items-center gap-2 t-label-md text-m-muted px-3 py-2 rounded-m-lg bg-m-low" role="status">
      {parts.length > 0 && <>
        <Icon name="shield" className="text-[16px]" />
        <span className="flex-1 min-w-[12rem]">This email has {parts.join(" and ")} turned off, in case it isn’t what it seems. Hover a link to see where it goes.</span>
        <span className="flex flex-wrap gap-1.5">
          {links > 0 && !e.links && <button type="button" className={btn} onClick={e.showLinks}>Show links</button>}
          {images > 0 && !e.images && <button type="button" className={btn} onClick={e.showImages}>Show images</button>}
          {e.alwaysForSender && <button type="button" className={btn} onClick={e.alwaysForSender} title={`Always show links and images from ${e.sender}`}>Always for this sender</button>}
        </span>
      </>}
      {e.links && suspicious > 0 && <span className="w-full flex items-center gap-2 text-m-error"><Icon name="warning" className="text-[16px]" />{suspicious} link{suspicious > 1 ? "s go" : " goes"} somewhere other than {suspicious > 1 ? "their" : "its"} text says, shown in red. You’ll be asked before {suspicious > 1 ? "they open" : "it opens"}.</span>}
    </div>
  );
}

export function SafeHtml({ html, inlineImages, exposure }: { html: string; inlineImages: Record<string, string>; exposure: Exposure }) {
  const frame = useRef<HTMLIFrameElement>(null);
  const [height, setHeight] = useState(120);
  const result = useMemo(() => sanitizeEmailHtml(html, inlineImages, { links: exposure.links, images: exposure.images }), [html, inlineImages, exposure.links, exposure.images]);

  useEffect(() => {
    const el = frame.current;
    if (!el) return;
    let observer: ResizeObserver | undefined;
    const onClick = (ev: MouseEvent) => {
      const a = (ev.target as Element | null)?.closest?.("a[data-mt-link=suspicious]");
      if (!a) return;
      ev.preventDefault();
      const href = a.getAttribute("href") ?? "";
      if (href && confirmSuspicious(href)) window.open(href, "_blank", "noopener,noreferrer");
    };
    const measure = () => {
      const doc = el.contentDocument, body = doc?.body;
      if (!doc || !body) return;
      doc.addEventListener("click", onClick);
      setHeight(Math.min(Math.max(body.scrollHeight + 8, 60), 20_000));
      observer?.disconnect();
      observer = new ResizeObserver(() => setHeight(Math.min(Math.max(body.scrollHeight + 8, 60), 20_000)));
      observer.observe(body);
    };
    el.addEventListener("load", measure);
    return () => { el.removeEventListener("load", measure); el.contentDocument?.removeEventListener("click", onClick); observer?.disconnect(); };
  }, [result.html]);

  return (
    <div className="space-y-2">
      <ExposureBar links={result.links} images={result.blockedImages} suspicious={result.suspiciousLinks} e={exposure} />
      <iframe
        ref={frame}
        title="Email content"
        sandbox="allow-same-origin allow-popups allow-popups-to-escape-sandbox"
        referrerPolicy="no-referrer"
        srcDoc={`<!doctype html><html><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="${framePolicy(exposure.images)}">${FRAME_STYLE}</head><body>${result.html}</body></html>`}
        className="w-full rounded-m-lg border border-m-line/60 bg-white"
        style={{ height }}
      />
    </div>
  );
}

/** A plain-text email, with its links shown or not under the same rules as HTML mail. */
export function SafeText({ text, exposure }: { text: string; exposure: Exposure }) {
  const paragraphs = useMemo(() => text.split(/\n{2,}/).map(p => splitTextLinks(p)), [text]);
  const links = paragraphs.flat().filter(s => "href" in s).length;
  return (
    <div className="space-y-space-md">
      <ExposureBar links={links} images={0} suspicious={0} e={exposure} />
      {paragraphs.map((segs, i) => (
        <p key={i} className="whitespace-pre-line break-words">
          {segs.map((s, j) => "href" in s
            ? exposure.links
              ? <a key={j} href={s.href} target="_blank" rel="noopener noreferrer" title={s.href} className="text-m-primary underline break-all">{s.text}</a>
              : <span key={j} title={`Link hidden: ${s.href}`} className="underline decoration-dotted cursor-help break-all">{s.text}</span>
            : <span key={j}>{s.text}</span>)}
        </p>
      ))}
    </div>
  );
}
