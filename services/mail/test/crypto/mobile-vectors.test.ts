// Opens keys and mail made by the mobile app's Go code, so a change on either side that breaks the
// other fails here. Remake them with `go test -run Write -update` in mobile/crypto-go.
import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { decryptMessageBody, decryptMessageHeader, deriveKeyPassphrase, readPublicKey, unlockPrivateKey } from "../../src/crypto";
import { validateKeyState } from "../../src/api/validate";

const read = (name: string) => JSON.parse(readFileSync(new URL(`../../../../mobile/testdata/${name}.json`, import.meta.url), "utf8"));
const phone = read("mobile-vectors");
const web = read("web-vectors");

describe("keys and mail made by the mobile app", () => {
  it("unlocks a phone-made key with the account password", async () => {
    const key = await unlockPrivateKey(phone.privateKey, await deriveKeyPassphrase(phone.password, phone.address));
    expect(key.getFingerprint()).toBe(phone.fingerprint);
    expect(key.getAlgorithmInfo().curve).toBe("ed25519Legacy");
    expect((await key.getEncryptionKey()).getAlgorithmInfo().curve).toBe("curve25519Legacy");
    expect(key.getUserIDs()).toEqual([`Carol Ünïcode <${phone.address}>`]);
    const { s2k, s2kUsage } = (await import("openpgp").then((o) => o.readPrivateKey({ armoredKey: phone.privateKey }))).keyPacket as unknown as { s2k: { t: number; p: number; encodedM: number }; s2kUsage: number };
    expect([s2kUsage, s2k.t, s2k.p, s2k.encodedM]).toEqual([253, 3, 4, 16]);
  });

  it("reads phone-sent mail and verifies who signed it", async () => {
    const alice = await unlockPrivateKey(web.alice.state.keys[0].privateKey, web.alice.passphrase);
    const opts = { decryptionKeys: [alice], verificationKeys: [await readPublicKey(phone.publicKey)] };
    const header = await decryptMessageHeader(phone.header, opts);
    expect(header).toEqual({ signature: "verified", header: { subject: "From a phone 🌿", preview: "Hi", fromName: "Carol", attachments: [] } });
    expect(await decryptMessageBody(Buffer.from(phone.body, "base64"), opts)).toEqual({ signature: "verified", body: { text: "Hi Alice" } });
    expect((await decryptMessageHeader(phone.unsigned, opts)).signature).toBe("unsigned");
  });

  it("the API accepts a phone-made key", async () => {
    const state = {
      version: 1, address: phone.address, primaryFingerprint: phone.fingerprint, recovery: null,
      keys: [{ fingerprint: phone.fingerprint, publicKey: phone.publicKey, privateKey: phone.privateKey, status: "active", createdAt: "2026-12-26T00:00:00.000Z" }],
    };
    await expect(validateKeyState(state, phone.address)).resolves.toBeTruthy();
  });
});
