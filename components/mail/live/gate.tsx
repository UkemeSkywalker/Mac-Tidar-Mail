"use client";

// Everything between "signed out" and "mailbox unlocked". The password is held only in this
// component's memory long enough to sign in and unlock the mailbox key, then dropped.
import NextLink from "next/link";
import { createContext, ReactNode, useCallback, useContext, useEffect, useRef, useState } from "react";
import { useSkin } from "../../skin-store";
import {
  createIndexedDbDeviceStore, InvalidRecoveryCodeError, lockedKeyCount, NoDeviceSessionError, resetMailboxKeys, resumeMailbox, setupMailboxKeys, startAutoLock, unlockMailbox, WrongPasswordError,
  type DeviceKeyStore, type MailboxKeyState, type MailboxSession,
} from "../crypto";
import { BrandMark } from "../../brand";
import { Icon } from "../ui";
import { ApiError, mailApi, publicBrand, type Brand, type ServerMailbox } from "./api";
import { COUNTRIES } from "./countries";
import { companyDomainFromHost } from "./host";
import { configureAuth, confirmResetPassword, confirmSignIn, confirmSignUp, getCurrentUser, keepSignedIn, resendSignUpCode, resetPassword, sessionRef, setKeepSignedIn, signIn, signOut, signUp } from "./auth";

export interface LiveSession {
  address: string;
  displayName: string;
  /** The company's name and logo, for an address on a verified customer domain. */
  brand: Brand | null;
  session: MailboxSession;
  lockedKeys: number;
  lock: () => void;
  signOut: () => Promise<void>;
  /** Ends every sign-in for this account, on every device. */
  signOutEverywhere: () => Promise<void>;
  /** Deletes the account and all its mail. Throws WrongPasswordError before anything changes. */
  deleteAccount: (password: string) => Promise<void>;
  openRecovery: () => void;
  /** Present when this account has more than one mailbox. */
  switchMailbox?: () => void;
}

const LiveContext = createContext<LiveSession | null>(null);

/** The unlocked mailbox, for components rendered inside <LiveGate>. */
export function useLiveSession(): LiveSession {
  const live = useContext(LiveContext);
  if (!live) throw new Error("useLiveSession must be used inside <LiveGate>");
  return live;
}

type Stage =
  | { s: "signin"; error?: string; info?: string } | { s: "totp"; error?: string } | { s: "newPassword"; error?: string }
  | { s: "forgot"; error?: string } | { s: "forgotCode"; error?: string } | { s: "working"; label: string }
  | { s: "signup"; error?: string } | { s: "confirmSignup"; error?: string; info?: string }
  | { s: "pick"; mailboxes: ServerMailbox[] } | { s: "switch"; mailboxes: ServerMailbox[]; error?: string }
  | { s: "recoveryShow"; code: string; file: string } | { s: "passwordChanged"; error?: string }
  | { s: "ready" } | { s: "locked"; error?: string } | { s: "fatal"; error: string };

const b64 = (s: string) => Uint8Array.from(atob(s), c => c.charCodeAt(0));

/** Set while a mailbox is locked, so a reload can't skip the password. */
const lockFlag = (address: string) => `mtmail-locked:${address}`;
function setLocked(address: string, locked: boolean) {
  try { if (locked) localStorage.setItem(lockFlag(address), "1"); else localStorage.removeItem(lockFlag(address)); } catch { /* storage blocked */ }
}
function isLocked(address: string): boolean {
  try { return localStorage.getItem(lockFlag(address)) === "1"; } catch { return true; }
}

function device(): DeviceKeyStore | null {
  try { return createIndexedDbDeviceStore(); } catch { return null; }
}

const errorText = (e: unknown) => {
  if (!(e instanceof Error)) return "Something went wrong.";
  if (e.name === "NotAuthorizedException" || e.name === "UserNotFoundException") return "Incorrect address or password.";
  if (e.name === "UsernameExistsException") return "That address is taken. Please choose another.";
  // The pre-sign-up check's own message, without Cognito's prefix.
  if (e.name === "UserLambdaValidationException") return e.message.replace(/^PreSignUp failed with error\s*/i, "").replace(/\.?$/, ".");
  if (e.name === "CodeMismatchException") return "That code isn’t right. Check the latest email and try again.";
  if (e.name === "ExpiredCodeException") return "That code has expired. Send a new one.";
  if (e.name === "InvalidPasswordException") return PASSWORD_RULES;
  return e.message;
};

// Matches the pool's policy: 8+ with mixed case, a number and a symbol. The password also locks the
// mailbox key (Argon2id), which is what slows down guessing.
const PASSWORD_RULES = "Use at least 8 characters, with upper- and lower-case letters, a number and a symbol.";
const strongEnough = (pw: string) => pw.length >= 8 && /[a-z]/.test(pw) && /[A-Z]/.test(pw) && /\d/.test(pw) && /[^A-Za-z0-9]/.test(pw);
const MAIL_DOMAIN = "mactidar.com";
const isMacTidarAddress = (v: string) => /@(?:[a-z0-9-]+\.)*mactidar\.com$/i.test(v.trim());

/** The Cognito username for what was typed: the @mactidar.com address ("ada" works too). */
// Big providers people use as backup emails; nobody's Mac Tidar Mail address is on them.
const BACKUP_PROVIDERS = /@(?:gmail|googlemail|outlook|hotmail|live|yahoo|icloud|me|aol|proton|protonmail|gmx|zoho|yandex)\.[a-z.]+$/;

/** A bare name means @mactidar.com; a full address can be on any domain connected to Mac Tidar Mail. */
function toUsername(input: string): string {
  const v = input.trim().toLowerCase();
  if (!v.includes("@")) return `${v}@${companyDomainFromHost() ?? MAIL_DOMAIN}`;
  if (BACKUP_PROVIDERS.test(v)) throw new Error("Sign in with your Mac Tidar Mail address. Your backup email is only for password resets.");
  return v;
}

/** What the sign-up form keeps between attempts (never the password). */
interface SignupDraft { first: string; middle: string; last: string; birthdate: string; country: string; phone: string; gender: string; local: string; backup: string }
const EMPTY_DRAFT: SignupDraft = { first: "", middle: "", last: "", birthdate: "", country: "", phone: "", gender: "", local: "", backup: "" };
const GENDER_OPTIONS = [["male", "Male"], ["female", "Female"], ["rather_not_say", "Rather not say"]] as const;
/** Latest birth date allowed (13 years ago today), as YYYY-MM-DD. */
const latestBirthdate = () => { const d = new Date(); d.setFullYear(d.getFullYear() - 13); return d.toISOString().slice(0, 10); };
/** E.164 from the country's dialling code and a national number ("0801 234 5678" → +2348012345678). */
function toE164(dial: string, phone: string): string {
  const digits = phone.replace(/[\s().-]/g, "");
  if (digits.startsWith("+")) return digits;
  if (digits.startsWith("00")) return `+${digits.slice(2)}`;
  return `+${dial}${digits.replace(/^0+/, "")}`;
}

function Shell({ children, title, subtitle, brand }: { children: ReactNode; title: string; subtitle?: string; brand?: Brand | null }) {
  return (
    <div className="min-h-dvh grid place-items-center bg-m-canvas p-4">
      <div className="w-full max-w-md bg-m-card rounded-m-xl shadow-xl border border-m-line p-space-xl">
        <div className="flex items-center gap-3 mb-6">
          {brand ? <>
            {/* eslint-disable-next-line @next/next/no-img-element -- static export serves images unoptimized */}
            {brand.logoUrl ? <img src={brand.logoUrl} alt="" className="h-10 w-10 rounded-m-lg object-contain bg-white border border-m-line" /> : <BrandMark className="h-10" />}
            <div className="min-w-0"><b className="t-headline-sm text-m-text block truncate">{brand.name}</b><span className="t-label-sm text-m-muted">on Mac Tidar Mail · zero-access encrypted</span></div>
          </> : <>
            <BrandMark className="h-10" />
            <div><b className="t-headline-sm text-m-text block">Mac Tidar Mail</b><span className="t-label-sm text-m-muted">Zero-access encrypted</span></div>
          </>}
        </div>
        <h1 className="t-headline-lg text-m-text">{title}</h1>
        {subtitle && <p className="t-body-md text-m-muted mt-1">{subtitle}</p>}
        <div className="mt-6 space-y-4">{children}</div>
      </div>
    </div>
  );
}

function Field({ label, ...props }: { label: string } & React.InputHTMLAttributes<HTMLInputElement>) {
  return (
    <label className="block">
      <span className="t-label-md text-m-muted">{label}</span>
      <input {...props} className="mt-1 w-full px-3 py-2.5 rounded-m-lg bg-m-low text-m-text t-body-md border border-m-line focus:outline-none focus:ring-2 focus:ring-m-brand/30" />
    </label>
  );
}
/** Password input with a show/hide toggle. */
function PasswordField({ label, hint, ...props }: { label: string; hint?: string } & React.InputHTMLAttributes<HTMLInputElement>) {
  const [show, setShow] = useState(false);
  return (
    <div>
      <label className="block">
        <span className="t-label-md text-m-muted">{label}</span>
        <span className="relative mt-1 block">
          <input {...props} type={show ? "text" : "password"} autoCapitalize="off" autoCorrect="off" spellCheck={false}
            className="w-full pl-3 pr-11 py-2.5 rounded-m-lg bg-m-low text-m-text t-body-md border border-m-line focus:outline-none focus:ring-2 focus:ring-m-brand/30" />
          <button type="button" onClick={() => setShow(v => !v)} aria-label={show ? "Hide password" : "Show password"} aria-pressed={show} title={show ? "Hide password" : "Show password"}
            className="absolute inset-y-0 right-0 px-3 flex items-center text-m-muted hover:text-m-text focus:outline-none focus-visible:text-m-text">
            <Icon name={show ? "visibility_off" : "visibility"} className="text-[20px]" />
          </button>
        </span>
      </label>
      {hint && <p className="t-label-sm text-m-muted mt-1">{hint}</p>}
    </div>
  );
}

/**
 * The sign-in address; "ada" and "ada@mactidar.com" both work. On a company's own mail.<domain>,
 * the domain is filled in: people type just their name.
 */
function AddressField({ value, onChange, autoComplete }: { value: string; onChange: (v: string) => void; autoComplete: string }) {
  const company = companyDomainFromHost();
  const input = "px-3 py-2.5 bg-m-low text-m-text t-body-md focus:outline-none";
  return (
    <label className="block">
      <span className="t-label-md text-m-muted">{company ? "Your address" : "Mac Tidar Mail address"}</span>
      {company && !value.includes("@") ? (
        <span className="mt-1 flex items-stretch rounded-m-lg border border-m-line bg-m-low focus-within:ring-2 focus-within:ring-m-brand/30 overflow-hidden">
          <input name="address" type="text" inputMode="email" required value={value} onChange={e => onChange(e.target.value)} autoComplete={autoComplete}
            autoCapitalize="off" autoCorrect="off" spellCheck={false} placeholder="you" className={`flex-1 min-w-0 ${input}`} />
          <span className="px-3 flex items-center t-body-md text-m-muted bg-m-mid">@{company}</span>
        </span>
      ) : (
        <input name="address" type="text" inputMode="email" required value={value} onChange={e => onChange(e.target.value)} autoComplete={autoComplete}
          autoCapitalize="off" autoCorrect="off" spellCheck={false} placeholder={`you@${company ?? MAIL_DOMAIN}`}
          className={`mt-1 w-full rounded-m-lg border border-m-line focus:ring-2 focus:ring-m-brand/30 ${input}`} />
      )}
    </label>
  );
}

const Primary = ({ children, ...p }: React.ButtonHTMLAttributes<HTMLButtonElement>) =>
  <button {...p} className="w-full py-2.5 rounded-m-lg bg-m-brand text-m-on-brand t-headline-sm hover:bg-m-brand-hover disabled:opacity-50">{children}</button>;
const Link = ({ children, ...p }: React.ButtonHTMLAttributes<HTMLButtonElement>) =>
  <button type="button" {...p} className="t-label-md text-m-primary hover:underline">{children}</button>;
const ErrorLine = ({ text }: { text?: string }) => text ? <p role="alert" className="t-label-md text-m-error">{text}</p> : null;

export function LiveGate({ children }: { children: ReactNode }) {
  const skin = useSkin();
  const [stage, setStage] = useState<Stage>({ s: "working", label: "Starting…" });
  /** The address typed on the sign-in and reset forms. */
  const [address, setAddress] = useState("");
  /** The company behind the address being typed, when it's on a verified customer domain. */
  // On mail.<company> the company is known before anything is typed.
  const company = companyDomainFromHost();
  const typedDomain = address.includes("@") ? address.trim().toLowerCase().split("@")[1] ?? "" : company ?? "";
  const brandable = /^[a-z0-9-]+(\.[a-z0-9-]+)+$/.test(typedDomain) && !/(^|\.)mactidar\.com$/.test(typedDomain) && !BACKUP_PROVIDERS.test(`@${typedDomain}`);
  const [fetchedBrand, setFetchedBrand] = useState<{ domain: string; brand: Brand | null } | null>(null);
  useEffect(() => {
    if (!brandable) return;
    let live = true;
    const t = setTimeout(() => { publicBrand(typedDomain).then(brand => { if (live) setFetchedBrand({ domain: typedDomain, brand }); }); }, 350);
    return () => { live = false; clearTimeout(t); };
  }, [brandable, typedDomain]);
  const signinBrand = brandable && fetchedBrand?.domain === typedDomain ? fetchedBrand.brand : null;
  const [draft, setDraft] = useState<SignupDraft>(EMPTY_DRAFT);
  const [recoveryOpen, setRecoveryOpen] = useState(false);
  const password = useRef<string>("");
  const mailbox = useRef<ServerMailbox | null>(null);
  /** Every mailbox on this account, and the one to open after a switch's fresh sign-in. */
  const boxes = useRef<ServerMailbox[]>([]);
  const target = useRef<string | null>(null);
  const [multiple, setMultiple] = useState(false);
  const keyState = useRef<{ state: MailboxKeyState; version: number } | null>(null);
  const [session, setSession] = useState<MailboxSession | null>(null);
  /** Render-side copy of the open mailbox (refs above are for async flows only). */
  const [opened, setOpened] = useState<{ address: string; displayName: string; lockedKeys: number; brand: Brand | null } | null>(null);
  const dev = useRef<DeviceKeyStore | null>(null);


  const saveKeys = async (state: MailboxKeyState) => {
    const mb = mailbox.current!, current = keyState.current;
    const { keyVersion } = await mailApi.saveKeys(mb.address, state, current?.version ?? mb.keyVersion);
    keyState.current = { state, version: keyVersion };
    setOpened({ address: mb.address, displayName: mb.displayName, lockedKeys: lockedKeyCount(state), brand: mb.brand ?? null });
  };

  /**
   * Lets this browser reopen the mailbox after a reload, until sign-out or the session expires.
   * Our server keeps half of the key (a new session per unlock); the browser keeps the sealed half.
   */
  const remember = (s: MailboxSession) => {
    setLocked(s.address, false);
    const device = dev.current;
    if (!device) return;
    (async () => {
      const old = sessionRef.get(s.address);
      if (old) await mailApi.endSession(old).catch(() => {});
      const { id, clientKey } = await mailApi.createSession(keepSignedIn());
      await s.rememberSession(device, b64(clientKey));
      sessionRef.set(s.address, id);
    })().catch(() => sessionRef.clear(s.address)); // without it, a reload just asks for the password
  };

  const finishUnlock = useCallback((s: MailboxSession) => {
    password.current = "";
    remember(s);
    setSession(s);
    setStage({ s: "ready" });
  }, []);

  async function openMailbox(mb: ServerMailbox) {
    mailbox.current = mb;
    setOpened({ address: mb.address, displayName: mb.displayName, lockedKeys: mb.keyState ? lockedKeyCount(mb.keyState) : 0, brand: mb.brand ?? null });
    // Reopened after a reload: no password in memory.
    if (!password.current) {
      // A new mailbox's key is made from the password, which a page reload doesn't have: ask for it
      // once, with the address filled in, and say why (this isn't an error).
      if (!mb.keyState) {
        await signOut().catch(() => {});
        setAddress(mb.address);
        return setStage({ s: "signin", info: "One last step: enter your password to create your encrypted mailbox. Your password is what locks it, so only you can open it." });
      }
      keyState.current = { state: mb.keyState, version: mb.keyVersion };
      const id = sessionRef.get(mb.address);
      if (isLocked(mb.address) || !dev.current || !id) return setStage({ s: "locked" });
      setStage({ s: "working", label: "Opening your mailbox…" });
      try {
        const clientKey = await mailApi.sessionKey(id);
        const { session: s, state, restored } = await resumeMailbox(mb.keyState, dev.current, b64(clientKey));
        if (restored.length) await saveKeys(state);
        // Same session: just open it (remember() would start a new one).
        password.current = ""; setSession(s); setStage({ s: "ready" });
        return;
      } catch (e) {
        if (e instanceof NoDeviceSessionError || (e instanceof ApiError && e.status === 404)) {
          sessionRef.clear(mb.address);
          await dev.current.forgetSession(mb.address).catch(() => {});
          return setStage({ s: "locked" });
        }
        throw e;
      }
    }
    if (!mb.keyState) {
      setStage({ s: "working", label: "Creating your mailbox key…" });
      const { state, session: s, recovery } = await setupMailboxKeys({ address: mb.address, password: password.current, displayName: mb.displayName }, { device: dev.current });
      keyState.current = { state, version: mb.keyVersion };
      await saveKeys(state);
      setSession(s);
      password.current = "";
      remember(s);
      setStage({ s: "recoveryShow", code: recovery.code, file: recovery.file });
      return;
    }
    keyState.current = { state: mb.keyState, version: mb.keyVersion };
    setStage({ s: "working", label: "Unlocking your mailbox…" });
    try {
      const { session: s, state, restored } = await unlockMailbox(mb.keyState, password.current, { device: dev.current });
      if (restored.length) await saveKeys(state);
      finishUnlock(s);
    } catch (e) {
      if (e instanceof WrongPasswordError) setStage({ s: "passwordChanged" });
      else throw e;
    }
  }

  async function afterSignIn() {
    setStage({ s: "working", label: "Finding your mailbox…" });
    const list = await mailApi.mailboxes();
    boxes.current = list;
    setMultiple(list.length > 1);
    const chosen = list.find(m => m.address === target.current);
    target.current = null;
    if (chosen) return openMailbox(chosen);
    if (!list.length) {
      // First sign-in after sign-up: open the account's own address.
      setStage({ s: "working", label: "Setting up your mailbox…" });
      let mb: ServerMailbox;
      try { mb = await mailApi.claim(); }
      catch (e) {
        // A Business sign-up whose domain isn't verified yet has no mailbox: its setup page is where it goes.
        const { username } = await getCurrentUser();
        // eslint-disable-next-line @next/next/no-location-assign-relative-destination -- a full load on purpose: nothing from this sign-in flow should carry over
        if (e instanceof ApiError && e.status === 409 && !isMacTidarAddress(username)) { location.assign("/business/"); return; }
        throw e;
      }
      boxes.current = [mb];
      return openMailbox(mb);
    }
    if (list.length > 1) return setStage({ s: "pick", mailboxes: list });
    await openMailbox(list[0]!);
  }

  // Stay signed in across reloads (like Gmail): reopen the mailbox with what this browser
  // remembered at sign-in, or ask for the password if it can't.
  useEffect(() => {
    configureAuth();
    dev.current = device();
    const signup = new URLSearchParams(location.search).get("mode") === "signup" && !companyDomainFromHost();
    (async () => {
      // "Open your mailbox" links (from the setup page) fill in the address.
      const prefill = new URLSearchParams(location.search).get("address");
      if (prefill && /^[^@\s]+@[^@\s]+$/.test(prefill)) setAddress(prefill.toLowerCase());
      try { await getCurrentUser(); } catch { return setStage(signup ? { s: "signup" } : { s: "signin", ...(prefill ? { info: "Sign in to open your mailbox." } : {}) }); }
      await afterSignIn();
    })().catch(() => signOut().catch(() => {}).finally(() => setStage({ s: "signin" })));
    // eslint-disable-next-line react-hooks/exhaustive-deps -- once, on load
  }, []);

  const run = (fn: () => Promise<void>, back: (error: string) => Stage) => fn().catch(e => setStage(back(e instanceof ApiError || e instanceof Error ? errorText(e) : "Something went wrong.")));

  async function doSignIn(pw: string) {
    password.current = pw;
    setStage({ s: "working", label: "Signing in…" });
    const username = toUsername(address);
    const res = await signIn({ username, password: pw });
    const step = res.nextStep.signInStep;
    if (step === "DONE") return afterSignIn();
    if (step === "CONFIRM_SIGN_IN_WITH_TOTP_CODE") return setStage({ s: "totp" });
    if (step === "CONFIRM_SIGN_IN_WITH_NEW_PASSWORD_REQUIRED") return setStage({ s: "newPassword" });
    if (step === "CONFIRM_SIGN_UP") {
      await resendSignUpCode({ username });
      return setStage({ s: "confirmSignup", info: "Your account isn’t verified yet. We’ve sent a new code to your backup email." });
    }
    if (step === "RESET_PASSWORD") return setStage({ s: "forgot", error: "Your password must be reset before you can sign in." });
    throw new Error("This account can’t sign in yet. Please contact support.");
  }

  const lock = useCallback(() => {
    if (session) setLocked(session.address, true);
    session?.lock(); setSession(null); setStage({ s: "locked" });
  }, [session]);

  useEffect(() => {
    if (stage.s !== "ready" || !session) return;
    return startAutoLock(session, { onLock: () => { setLocked(session.address, true); setSession(null); setStage({ s: "locked" }); } });
  }, [stage.s, session]);

  /** Ends this browser's session: our half of the key is deleted, then the sealed half. */
  const doSignOut = useCallback(async (everywhere = false) => {
    session?.lock(); setSession(null); password.current = "";
    const addr = mailbox.current?.address;
    if (everywhere) await mailApi.endAllSessions().catch(() => {});
    if (addr) {
      const id = sessionRef.get(addr);
      if (id && !everywhere) await mailApi.endSession(id).catch(() => {});
      sessionRef.clear(addr); setLocked(addr, false);
      await dev.current?.forgetSession(addr).catch(() => {});
    }
    // global: also revokes the sign-in tokens on every device.
    await signOut(everywhere ? { global: true } : undefined).catch(() => signOut().catch(() => {}));
    setStage({ s: "signin" });
  }, [session]);

  const deleteAccount = useCallback(async (typed: string) => {
    const addr = mailbox.current?.address, ks = keyState.current;
    if (!addr || !ks) return;
    // Check it here first, so a typing mistake doesn't sign anyone out.
    (await unlockMailbox(ks.state, typed)).session.lock();
    await signOut().catch(() => {});
    if (!(await signIn({ username: addr, password: typed })).isSignedIn) throw new Error("Sign in again, then try once more.");
    await mailApi.deleteAccount(addr);
    await doSignOut();
    setStage({ s: "signin", info: "Your account and all its mail have been deleted." });
  }, [doSignOut]);

  // Each mailbox key is unlocked with the password, which is never kept; switching signs in again.
  const switchMailbox = useCallback(() => {
    session?.lock(); setSession(null); password.current = "";
    setStage({ s: "switch", mailboxes: boxes.current.filter(m => m.address !== mailbox.current?.address) });
  }, [session]);

  const wrap = (node: ReactNode) => <div className={`mail-root mail-skin-${skin} t-body-md antialiased`}>{node}</div>;
  const form = (e: React.FormEvent<HTMLFormElement>) => { e.preventDefault(); return new FormData(e.currentTarget); };
  const field = (f: FormData, name: string) => String(f.get(name) ?? "");

  /** Bring locked keys back with the recovery file/code or the previous password, then reload with them. */
  async function recoverOlderKeys(input: string, kind: "recovery" | "password") {
    const ks = keyState.current, s = session;
    if (!ks || !s) return;
    const result = kind === "password" ? await s.unlockWithOldPassword(ks.state, input) : await s.restoreWithRecovery(ks.state, input, { device: dev.current });
    if (!result.restored.length) throw new Error("No locked keys could be opened with that.");
    await saveKeys(result.state);
    setRecoveryOpen(false);
    location.reload();
  }

  if (stage.s === "ready" && session && opened) {
    const live: LiveSession = {
      address: opened.address, displayName: opened.displayName, brand: opened.brand, session,
      lockedKeys: opened.lockedKeys, lock, signOut: () => doSignOut(), signOutEverywhere: () => doSignOut(true), deleteAccount, openRecovery: () => setRecoveryOpen(true),
      ...(multiple ? { switchMailbox } : {}),
    };
    return <>
      <LiveContext.Provider value={live}>{children}</LiveContext.Provider>
      {recoveryOpen && <div className={`mail-root mail-skin-${skin} t-body-md antialiased`}><RecoveryDialog onClose={() => setRecoveryOpen(false)} recover={recoverOlderKeys} /></div>}
    </>;
  }

  switch (stage.s) {
    case "working":
      return wrap(<div className="min-h-dvh grid place-items-center bg-m-canvas text-m-muted"><div className="flex items-center gap-3 t-body-md"><span className="w-4 h-4 rounded-full border-2 border-m-brand border-t-transparent animate-spin" />{stage.label}</div></div>);
    case "signin":
      return wrap(<Shell brand={signinBrand} title="Sign in" subtitle={signinBrand ? `Use your @${typedDomain} address.` : "Use your @mactidar.com address, or your address on your company’s domain."}>
        {stage.info && <p className="t-body-sm text-m-text bg-m-low rounded-m-lg px-3 py-2 flex items-start gap-2"><Icon name="info" className="text-[18px] text-m-primary shrink-0 mt-0.5" />{stage.info}</p>}
        <form className="space-y-4" onSubmit={e => { const f = form(e); setKeepSignedIn(f.get("keep") === "on"); run(() => doSignIn(field(f, "password")), error => ({ s: "signin", error })); }}>
          <AddressField value={address} onChange={setAddress} autoComplete="username" />
          <PasswordField label="Password" name="password" autoComplete="current-password" required />
          <label className="flex items-start gap-2 t-body-md text-m-text">
            <input type="checkbox" name="keep" className="mt-1" defaultChecked={keepSignedIn()} />
            <span>Keep me signed in on this device<span className="block t-label-sm text-m-muted">Leave unticked on shared computers: closing the tab signs you out.</span></span>
          </label>
          <ErrorLine text={stage.error} />
          <Primary type="submit">Sign in</Primary>
        </form>
        <div className="flex justify-between"><Link onClick={() => setStage({ s: "forgot" })}>Forgot password?</Link>{!company && <NextLink href="/" className="t-label-md text-m-muted hover:underline">Back to home</NextLink>}</div>
        {company
          ? <p className="t-body-sm text-m-muted text-center pt-2 border-t border-m-line">No address yet? Ask whoever manages email at {signinBrand?.name ?? company}.</p>
          : <p className="t-body-sm text-m-muted text-center pt-2 border-t border-m-line">New to Mac Tidar Mail? <Link onClick={() => setStage({ s: "signup" })}>Create an account</Link></p>}
      </Shell>);
    case "signup": {
      const country = COUNTRIES.find(c => c.code === draft.country);
      return wrap(<Shell title="Create your account" subtitle="Your @mactidar.com address is how you sign in.">
        <form className="space-y-4" onSubmit={e => { const f = form(e); run(async () => {
          const d: SignupDraft = { first: field(f, "first").trim(), middle: field(f, "middle").trim(), last: field(f, "last").trim(), birthdate: field(f, "birthdate"),
            country: field(f, "country"), phone: field(f, "phone").trim(), gender: field(f, "gender"), local: field(f, "local").trim().toLowerCase(), backup: field(f, "backup").trim().toLowerCase() };
          setDraft(d);
          const pw = field(f, "password"), c = COUNTRIES.find(x => x.code === d.country);
          if (!c) throw new Error("Choose your country.");
          if (!d.gender) throw new Error("Choose a gender option.");
          if (isMacTidarAddress(d.backup)) throw new Error("Use a backup email outside Mac Tidar (Gmail, Outlook…), so you can always reset your password.");
          if (!strongEnough(pw)) throw new Error(PASSWORD_RULES);
          const username = `${d.local}@${MAIL_DOMAIN}`;
          setAddress(username); password.current = pw;
          setStage({ s: "working", label: "Creating your account…" });
          const r = await signUp({ username, password: pw, options: { userAttributes: {
            email: d.backup, given_name: d.first, family_name: d.last, ...(d.middle ? { middle_name: d.middle } : {}),
            birthdate: d.birthdate, phone_number: toE164(c.dial, d.phone), gender: d.gender, "custom:country": c.code,
          } } });
          if (r.nextStep.signUpStep === "DONE") return doSignIn(pw);
          setStage({ s: "confirmSignup" });
        }, error => ({ s: "signup", error })); }}>
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
            <Field label="First name" name="first" autoComplete="given-name" required maxLength={40} defaultValue={draft.first} />
            <Field label="Last name" name="last" autoComplete="family-name" required maxLength={40} defaultValue={draft.last} />
          </div>
          <Field label="Middle name (optional)" name="middle" autoComplete="additional-name" maxLength={40} defaultValue={draft.middle} />
          <Field label="Date of birth" name="birthdate" type="date" autoComplete="bday" required min="1906-01-01" max={latestBirthdate()} defaultValue={draft.birthdate} />
          <label className="block">
            <span className="t-label-md text-m-muted">Country</span>
            <select name="country" required autoComplete="country" value={draft.country} onChange={e => setDraft(d => ({ ...d, country: e.target.value }))}
              className="mt-1 w-full px-3 py-2.5 rounded-m-lg bg-m-low text-m-text t-body-md border border-m-line focus:outline-none focus:ring-2 focus:ring-m-brand/30">
              <option value="" disabled>Choose your country</option>
              {COUNTRIES.map(c => <option key={c.code} value={c.code}>{c.name}</option>)}
            </select>
          </label>
          <label className="block">
            <span className="t-label-md text-m-muted">Phone number</span>
            <span className="mt-1 flex items-stretch rounded-m-lg border border-m-line bg-m-low focus-within:ring-2 focus-within:ring-m-brand/30 overflow-hidden">
              <span className="px-3 flex items-center t-body-md text-m-muted bg-m-mid">{country ? `+${country.dial}` : "+…"}</span>
              <input name="phone" type="tel" inputMode="tel" autoComplete="tel-national" required maxLength={20} pattern="[+0-9 ().\-]{6,20}" defaultValue={draft.phone}
                className="flex-1 min-w-0 px-3 py-2.5 bg-transparent text-m-text t-body-md focus:outline-none" />
            </span>
          </label>
          <fieldset>
            <legend className="t-label-md text-m-muted">Gender</legend>
            <div className="mt-1 flex flex-wrap gap-2">
              {GENDER_OPTIONS.map(([v, label]) => <label key={v} className="flex items-center gap-2 px-3 py-2 rounded-m-lg border border-m-line bg-m-low cursor-pointer t-body-md text-m-text has-[:checked]:border-m-brand">
                <input type="radio" name="gender" value={v} required defaultChecked={draft.gender === v} />{label}
              </label>)}
            </div>
          </fieldset>
          <label className="block">
            <span className="t-label-md text-m-muted">Your new address</span>
            <span className="mt-1 flex items-stretch rounded-m-lg border border-m-line bg-m-low focus-within:ring-2 focus-within:ring-m-brand/30 overflow-hidden">
              <input name="local" required minLength={3} maxLength={30} pattern="[A-Za-z0-9]([A-Za-z0-9]|[._\-](?=[A-Za-z0-9])){2,29}" autoCapitalize="off" autoCorrect="off" spellCheck={false} defaultValue={draft.local}
                className="flex-1 min-w-0 px-3 py-2.5 bg-transparent text-m-text t-body-md focus:outline-none" />
              <span className="px-3 flex items-center t-body-md text-m-muted bg-m-mid">@{MAIL_DOMAIN}</span>
            </span>
            <span className="t-label-sm text-m-muted mt-1 block">You sign in with this. 3–30 letters or numbers; dots, dashes and underscores allowed between them. It can’t be changed later.</span>
          </label>
          <div>
            <Field label="Backup email" name="backup" type="email" autoComplete="email" required defaultValue={draft.backup} />
            <p className="t-label-sm text-m-muted mt-1">Your current email (Gmail, Outlook…). Only used to send your sign-up and password-reset codes. You can’t sign in with it.</p>
          </div>
          <PasswordField label="Password" name="password" autoComplete="new-password" minLength={8} required hint={PASSWORD_RULES} />
          <ErrorLine text={stage.error} />
          <Primary type="submit">Create account</Primary>
        </form>
        <p className="t-body-sm text-m-muted">Your password also locks your mailbox key. Mac Tidar never sees it and can’t read your mail.</p>
        <p className="t-body-sm text-m-muted text-center pt-2 border-t border-m-line">Already have an account? <Link onClick={() => setStage({ s: "signin" })}>Sign in</Link></p>
      </Shell>);
    }
    case "confirmSignup":
      return wrap(<Shell title="Check your email" subtitle={stage.info ?? `We sent a 6-digit code to ${draft.backup || "your backup email"}. It can take a minute to arrive.`}>
        <form className="space-y-4" onSubmit={e => { const f = form(e); run(async () => {
          await confirmSignUp({ username: toUsername(address), confirmationCode: field(f, "code").trim() });
          await doSignIn(password.current);
        }, error => ({ s: "confirmSignup", error })); }}>
          <Field label="Code" name="code" inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}" required autoFocus />
          <ErrorLine text={stage.error} /><Primary type="submit">Verify</Primary>
        </form>
        <div className="flex justify-between">
          <Link onClick={() => run(async () => { await resendSignUpCode({ username: toUsername(address) }); setStage({ s: "confirmSignup", info: "New code sent to your backup email." }); }, error => ({ s: "confirmSignup", error }))}>Send a new code</Link>
          <Link onClick={() => setStage({ s: "signup" })}>Back</Link>
        </div>
      </Shell>);
    case "totp":
      return wrap(<Shell brand={signinBrand} title="Two-step verification" subtitle="Enter the 6-digit code from your authenticator app.">
        <form className="space-y-4" onSubmit={e => { const f = form(e); run(async () => { const r = await confirmSignIn({ challengeResponse: field(f, "code").trim() }); if (r.nextStep.signInStep !== "DONE") throw new Error("Verification incomplete"); await afterSignIn(); }, error => ({ s: "totp", error })); }}>
          <Field label="Code" name="code" inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}" required />
          <ErrorLine text={stage.error} /><Primary type="submit">Verify</Primary>
        </form>
      </Shell>);
    case "newPassword":
      return wrap(<Shell brand={signinBrand} title="Choose a new password" subtitle="Your account needs a new password before first use.">
        <form className="space-y-4" onSubmit={e => { const f = form(e); run(async () => { const pw = field(f, "password"); password.current = pw; const r = await confirmSignIn({ challengeResponse: pw }); if (r.nextStep.signInStep !== "DONE") throw new Error("Sign-in incomplete"); await afterSignIn(); }, error => ({ s: "newPassword", error })); }}>
          <PasswordField label="New password" name="password" autoComplete="new-password" minLength={8} required hint={PASSWORD_RULES} />
          <ErrorLine text={stage.error} /><Primary type="submit">Continue</Primary>
        </form>
      </Shell>);
    case "forgot":
      return wrap(<Shell brand={signinBrand} title="Reset your password" subtitle="Enter your Mac Tidar Mail address. We’ll send a code to its backup email.">
        <form className="space-y-4" onSubmit={e => { form(e); run(async () => {
          await resetPassword({ username: toUsername(address) });
          setStage({ s: "forgotCode" });
        }, error => ({ s: "forgot", error })); }}>
          <AddressField value={address} onChange={setAddress} autoComplete="username" />
          <ErrorLine text={stage.error} /><Primary type="submit">Send code</Primary>
        </form>
        <Link onClick={() => setStage({ s: "signin" })}>Back to sign in</Link>
      </Shell>);
    case "forgotCode":
      return wrap(<Shell brand={signinBrand} title="Enter the code" subtitle="Check your backup email for a 6-digit code, then choose a new password. Your mail is never lost: new mail works straight away, and older mail can be recovered.">
        <form className="space-y-4" onSubmit={e => { const f = form(e); run(async () => {
          const pw = field(f, "password");
          if (!strongEnough(pw)) throw new Error(PASSWORD_RULES);
          await confirmResetPassword({ username: toUsername(address), confirmationCode: field(f, "code").trim(), newPassword: pw });
          await doSignIn(pw);
        }, error => ({ s: "forgotCode", error })); }}>
          <Field label="Code" name="code" inputMode="numeric" autoComplete="one-time-code" required />
          <PasswordField label="New password" name="password" autoComplete="new-password" minLength={8} required hint={PASSWORD_RULES} />
          <ErrorLine text={stage.error} /><Primary type="submit">Reset password</Primary>
        </form>
      </Shell>);
    case "pick":
      return wrap(<Shell title="Choose a mailbox">
        {stage.mailboxes.map(m => <button key={m.address} type="button" onClick={() => run(() => openMailbox(m), error => ({ s: "fatal", error }))} className="w-full flex items-center justify-between p-3 rounded-m-xl border border-m-line hover:bg-m-low text-left"><span><b className="block t-headline-sm text-m-text">{m.displayName}</b><span className="t-body-sm text-m-muted">{m.address}</span></span><Icon name="arrow_forward" className="text-m-muted" /></button>)}
      </Shell>);
    case "switch": {
      const others = stage.mailboxes;
      return wrap(<Shell title="Switch mailbox" subtitle="Enter your password to unlock the other mailbox.">
        <form className="space-y-4" onSubmit={e => { const f = form(e); run(async () => {
          await signOut().catch(() => {});
          target.current = field(f, "mailbox");
          await doSignIn(field(f, "password"));
        }, error => ({ s: "switch", mailboxes: others, error })); }}>
          <div className="space-y-2">
            {others.map((m, i) => <label key={m.address} className="flex items-center gap-3 p-3 rounded-m-xl border border-m-line hover:bg-m-low cursor-pointer">
              <input type="radio" name="mailbox" value={m.address} defaultChecked={i === 0} required />
              <span><b className="block t-headline-sm text-m-text">{m.displayName}</b><span className="t-body-sm text-m-muted">{m.address}</span></span>
            </label>)}
          </div>
          <PasswordField label="Password" name="password" autoComplete="current-password" required autoFocus />
          <ErrorLine text={stage.error} /><Primary type="submit">Open mailbox</Primary>
        </form>
        <Link onClick={() => doSignOut()}>Sign out instead</Link>
      </Shell>);
    }
    case "recoveryShow":
      return wrap(<RecoveryCode code={stage.code} file={stage.file} address={opened?.address ?? ""} onDone={() => setStage({ s: "ready" })} />);
    case "passwordChanged":
      return wrap(<Shell title="Your password changed" subtitle="Your mailbox key was locked with your previous password. Choose how to continue.">
        <form className="space-y-3" onSubmit={e => { const f = form(e); run(async () => {
          // New key under the current password, then bring the old keys back onto it.
          const { session: s, state } = await resetMailboxKeys(keyState.current!.state, password.current, { device: dev.current });
          let restoredState = state;
          try { restoredState = (await s.unlockWithOldPassword(state, field(f, "old"))).state; }
          catch (e) { if (e instanceof WrongPasswordError) throw new Error("That previous password didn’t match."); throw e; }
          await saveKeys(restoredState);
          finishUnlock(s);
        }, error => ({ s: "passwordChanged", error })); }}>
          <PasswordField label="Previous password" name="old" autoComplete="off" required />
          <Primary type="submit">Unlock with previous password</Primary>
        </form>
        <div className="t-label-md text-m-muted text-center">or</div>
        <Primary onClick={() => run(async () => {
          setStage({ s: "working", label: "Creating a new key…" });
          const { session: s, state } = await resetMailboxKeys(keyState.current!.state, password.current, { device: dev.current });
          await saveKeys(state);
          finishUnlock(s);
        }, error => ({ s: "passwordChanged", error }))}>Start with a new key</Primary>
        <p className="t-body-sm text-m-muted">New mail is readable immediately. Older mail stays locked until you recover it with your recovery file, your previous password, or a device that’s still signed in.</p>
        <ErrorLine text={stage.error} />
      </Shell>);
    case "locked":
      return wrap(<Shell title="Mailbox locked" subtitle={`Locked after inactivity. Enter your password to unlock ${opened?.address ?? "your mailbox"}.`}>
        <form className="space-y-4" onSubmit={e => { const f = form(e); run(async () => {
          setStage({ s: "working", label: "Unlocking…" });
          try {
            const { session: s, state, restored } = await unlockMailbox(keyState.current!.state, field(f, "password"), { device: dev.current });
            if (restored.length) await saveKeys(state);
            finishUnlock(s);
          } catch (e) { if (e instanceof WrongPasswordError) throw new Error("Incorrect password."); throw e; }
        }, error => ({ s: "locked", error })); }}>
          <PasswordField label="Password" name="password" autoComplete="current-password" required autoFocus />
          <ErrorLine text={stage.error} /><Primary type="submit">Unlock</Primary>
        </form>
        <Link onClick={() => doSignOut()}>Sign out instead</Link>
      </Shell>);
    case "fatal":
      return wrap(<Shell title="Couldn't open your mailbox" subtitle={stage.error}><Primary onClick={() => doSignOut()}>Back to sign in</Primary></Shell>);
    default:
      return null;
  }
}

function RecoveryCode({ code, file, address, onDone }: { code: string; file: string; address: string; onDone: () => void }) {
  const [saved, setSaved] = useState(false);
  const download = () => {
    const url = URL.createObjectURL(new Blob([file], { type: "text/plain" }));
    const a = document.createElement("a"); a.href = url; a.download = `mactidar-mail-recovery-${address}.txt`; a.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
    setSaved(true);
  };
  return (
    <Shell title="Save your recovery file" subtitle="This is the only way to open old mail if you forget your password and lose access to every signed-in device. Mac Tidar can't recover it for you.">
      <div className="p-3 rounded-m-lg bg-m-low border border-m-line font-mono t-body-sm text-m-text break-all select-all">{code}</div>
      <Primary onClick={download}><span className="inline-flex items-center gap-2"><Icon name="download" className="text-[18px]" />Download recovery file</span></Primary>
      <label className="flex items-start gap-2 t-body-md text-m-text">
        <input type="checkbox" className="mt-1" checked={saved} onChange={e => setSaved(e.target.checked)} />
        <span>I’ve saved my recovery file somewhere safe (not in this mailbox).</span>
      </label>
      <Primary disabled={!saved} onClick={onDone}>Open my mailbox</Primary>
    </Shell>
  );
}

function RecoveryDialog({ onClose, recover }: { onClose: () => void; recover: (input: string, kind: "recovery" | "password") => Promise<void> }) {
  const [kind, setKind] = useState<"recovery" | "password">("recovery");
  const [value, setValue] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  return (
    <div className="fixed inset-0 z-[90] grid place-items-center bg-black/40 p-4" onMouseDown={e => { if (e.target === e.currentTarget) onClose(); }}>
      <div className="w-full max-w-md bg-m-card rounded-m-xl shadow-2xl border border-m-line p-space-lg space-y-4" role="dialog" aria-label="Recover older mail">
        <div className="flex items-center justify-between"><b className="t-headline-md text-m-text">Recover older mail</b><button type="button" onClick={onClose} aria-label="Close"><Icon name="close" className="text-m-muted" /></button></div>
        <div className="flex gap-1 bg-m-low p-1 rounded-m-lg">
          {(["recovery", "password"] as const).map(k => <button key={k} type="button" onClick={() => { setKind(k); setValue(""); setError(""); }} className={`flex-1 py-1.5 rounded-m t-label-md ${kind === k ? "bg-m-card text-m-text shadow-xs" : "text-m-muted"}`}>{k === "recovery" ? "Recovery file or code" : "Previous password"}</button>)}
        </div>
        {kind === "recovery" ? <>
          <textarea value={value} onChange={e => setValue(e.target.value)} rows={4} placeholder="Paste your recovery code, or choose the file below" className="w-full p-3 rounded-m-lg bg-m-low text-m-text t-body-sm font-mono border border-m-line focus:outline-none" />
          <input type="file" accept=".txt,text/plain" onChange={async e => { const f = e.target.files?.[0]; if (f && f.size < 20_000) setValue(await f.text()); }} className="t-body-sm text-m-muted" />
        </> : <PasswordField label="Previous password" value={value} onChange={e => setValue(e.target.value)} autoComplete="off" />}
        {error && <p role="alert" className="t-label-md text-m-error">{error}</p>}
        <Primary disabled={!value || busy} onClick={async () => {
          setBusy(true); setError("");
          try { await recover(value, kind); } catch (e) { setError(e instanceof InvalidRecoveryCodeError || e instanceof WrongPasswordError ? "That didn’t match. Check it and try again." : errorText(e)); } finally { setBusy(false); }
        }}>{busy ? "Recovering…" : "Recover"}</Primary>
      </div>
    </div>
  );
}
