"use client";
// The verified domains this account owns (empty for everyone else), for the "Manage …" link and
// the owner's welcome. Fetched once per page load and shared.
import { useEffect, useState } from "react";
import { mailApi, type DomainView } from "./api";

let cached: Promise<DomainView[]> | null = null;
export function useOwnedDomains(): DomainView[] {
  const [domains, setDomains] = useState<DomainView[]>([]);
  useEffect(() => {
    cached ??= mailApi.domains().then(r => r.domains.filter(d => d.status !== "pending")).catch(() => { cached = null; return []; });
    let live = true;
    void cached.then(d => { if (live) setDomains(d); });
    return () => { live = false; };
  }, []);
  return domains;
}
