// What the phone app really sends, checked with the rules the mail service uses. Record it again with
// `./gradlew :core:iosSimulatorArm64Test -Precord=<folder>` in mobile/. It holds made-up mail only.
import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { validateSend } from "../../src/api/send-validate";
import { validateKeyState, validatePatch, validateSettings, validateSks } from "../../src/api/validate";

type Sent = { route: string; body: Record<string, unknown> };
const sent: Sent[] = JSON.parse(readFileSync(new URL("../../../../mobile/testdata/mobile-requests.json", import.meta.url), "utf8"));
const matching = (route: RegExp) => { const found = sent.filter(r => route.test(r.route)); expect(found.length).toBeGreaterThan(0); return found; };
const address = (route: string) => decodeURIComponent(route.split("/")[3] ?? "");

describe("requests from the phone app", () => {
  it("uploads keys the service accepts", async () => {
    for (const r of matching(/^PUT .*\/keys$/)) { await validateKeyState(r.body.keyState, address(r.route)); expect(r.body.expectedVersion).toBeTypeOf("number"); }
  });
  it("sends mail the service accepts", () => { for (const r of matching(/\/send$/)) validateSend(r.body, ["mactidar.com"]); });
  it("changes messages the way the service expects", () => { for (const r of matching(/^PATCH .*\/messages$/)) validatePatch(r.body); });
  it("saves settings, drafts and sign-ins the service accepts", () => {
    for (const r of matching(/\/settings$/)) validateSettings(r.body);
    for (const r of matching(/\/drafts\//)) { expect(r.route).toMatch(/\/drafts\/[A-Za-z0-9_-]{4,64}$/); expect(r.body.blob).toMatch(/^-----BEGIN PGP MESSAGE-----[\s\S]+-----END PGP MESSAGE-----\s*$/); }
    for (const r of matching(/\/v1\/sessions$/)) { expect(r.body.persistent).toBeTypeOf("boolean"); expect(JSON.stringify(r.body).length).toBeLessThanOrEqual(200); }
  });
  it("deletes messages the way the service expects", () => { for (const r of sent.filter(x => x.route.endsWith("/messages/delete"))) validateSks(r.body); });
});
