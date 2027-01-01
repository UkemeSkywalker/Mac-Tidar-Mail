// Makes the test keys and mail that the mobile app must be able to open, using the same code the
// web app runs. Everything is synthetic: the accounts don't exist and the passwords are public.
//
//   npm run mobile-vectors
//
// Bundled before running (see package.json) so openpgp is loaded once: keys made by one copy of the
// library don't work in another.
import { writeFileSync } from "node:fs";
import {
  deriveKeyPassphrase,
  encryptAttachment,
  encryptBlob,
  encryptInboundMessage,
  readPublicKey,
} from "../src/crypto";
import { resetMailboxKeys, setupMailboxKeys } from "../../../components/mail/crypto/keyring";

const out = process.argv[2];
if (!out) throw new Error("Usage: mobile-vectors <output file>");
const b64 = (b: Uint8Array) => Buffer.from(b).toString("base64");
const json = (v: unknown) => new TextEncoder().encode(JSON.stringify(v));

const alice = { address: "alice@example.test", password: "Synthetic-Pass-1!", displayName: "Alice Ünïcode" };
const bob = { address: "bob@example.test", password: "Synthetic-Pass-2!", displayName: "Bob" };

// Default Argon2 cost on purpose: phones have to open exactly what production makes.
const a = await setupMailboxKeys(alice);
const b = await setupMailboxKeys(bob);
const alicePublic = await readPublicKey(a.state.keys[0]!.publicKey);

const parts = {
  header: {
    subject: "Q3 roadmap: naïve café 🌿",
    preview: "Here is the plan",
    fromName: bob.displayName,
    attachments: [{ filename: "plan.txt", contentType: "text/plain", size: 11 }],
  },
  body: { text: "Here is the plan.\n\nBob", html: "<p>Here is the <b>plan</b>.</p>" },
};
const attachment = new TextEncoder().encode("hello plan!");

// Mac Tidar to Mac Tidar: signed by Bob, encrypted to Alice and Bob.
const signed = await b.session.encryptMessage(parts, [alicePublic]);
const signedAttachment = await encryptAttachment(attachment, {
  encryptionKeys: [alicePublic, b.session.primaryPublicKey()],
  signingKey: b.session.signingKey(),
});

// Outside mail: encrypted on arrival by the inbound Lambda, unsigned.
const inbound = await encryptInboundMessage(
  {
    from: { name: "Outside Sender", address: "sender@outside.test" },
    subject: "Hello from outside",
    text: "Plain hello",
    attachments: [],
  },
  a.state.keys[0]!.publicKey,
);

const settings = { v: 1, labels: [{ id: "l1", name: "Travel", tone: "custom" }], signature: "Alice", density: "comfortable", notifications: true };
const settingsBlob = await encryptBlob(json(settings), {
  encryptionKeys: [a.session.primaryPublicKey()],
  signingKey: a.session.signingKey(),
});

// Alice after a password reset with no device copy: a new primary key, and the old key locked.
const newPassword = "Synthetic-Pass-3!";
const reset = await resetMailboxKeys(a.state, newPassword);

writeFileSync(
  out,
  `${JSON.stringify(
    {
      note: "Synthetic test data made by services/mail/scripts/mobile-vectors.ts. No real account, key or mail.",
      alice: { ...alice, passphrase: await deriveKeyPassphrase(alice.password, alice.address), state: a.state, recoveryCode: a.recovery.code, recoveryFile: a.recovery.file },
      bob: { ...bob, passphrase: await deriveKeyPassphrase(bob.password, bob.address), state: b.state },
      signed: { expected: parts, header: signed.header, body: b64(signed.body), attachment: b64(signedAttachment), attachmentText: "hello plan!" },
      inbound: { expected: { subject: "Hello from outside", fromName: "Outside Sender", text: "Plain hello" }, header: inbound.header, body: b64(inbound.body) },
      settings: { expected: settings, blob: settingsBlob },
      reset: { newPassword, state: reset.state },
    },
    null,
    1,
  )}\n`,
);
console.log(`Wrote ${out}`);
