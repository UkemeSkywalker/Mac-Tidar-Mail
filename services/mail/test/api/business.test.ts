// Business sign-up: accounts on the company's own domain, competing claims decided by each
// claim's ownership record, company logos, and the 15-minute check with its reminders.
import { DynamoDBClient } from "@aws-sdk/client-dynamodb";
import { DeleteCommand, DynamoDBDocumentClient, GetCommand, PutCommand, QueryCommand, TransactWriteCommand, UpdateCommand } from "@aws-sdk/lib-dynamodb";
import { CopyObjectCommand, DeleteObjectCommand, HeadObjectCommand, S3Client } from "@aws-sdk/client-s3";
import { CognitoIdentityProviderClient } from "@aws-sdk/client-cognito-identity-provider";
import { CreateEmailIdentityCommand, DeleteEmailIdentityCommand, GetEmailIdentityCommand, SendEmailCommand, SESv2Client } from "@aws-sdk/client-sesv2";
import { mockClient } from "aws-sdk-client-mock";
import type { APIGatewayProxyEventV2WithJWTAuthorizer, PreSignUpTriggerEvent } from "aws-lambda";
import { beforeEach, describe, expect, it } from "vitest";
import { createHandler, type UserAdmin } from "../../src/api/handler";
import type { WebHosts } from "../../src/shared/webhost";
import { createHandler as createAuth } from "../../src/auth/handler";
import { linksOnlyTo, sentEmail } from "../helpers";
import { NO_CLAIM_CHECKS, type ClaimItem, type DomainItem, type PersonItem, type Resolver } from "../../src/shared/domains";

const MX = "inbound-smtp.af-south-1.amazonaws.com";
const TOKENS = ["aaa", "bbb", "ccc"];
const ddb = mockClient(DynamoDBDocumentClient);
const ses = mockClient(SESv2Client);
const s3 = mockClient(S3Client);

let removed: string[];
const users: UserAdmin = { invite: async () => "sub-new", resendInvite: async () => {}, remove: async a => { removed.push(a); } };
const accounts: Record<string, { sub: string; email: string }> = {
  "ceo@zetca.pro": { sub: "sub-ceo", email: "ceo.backup@gmail.com" },
  "squat@zetca.pro": { sub: "sub-squat", email: "squat@gmail.com" },
  "ada@mactidar.com": { sub: "sub-ada", email: "ada@gmail.com" },
};

/** A DNS zone in memory; anything not listed doesn't exist. */
let zone: { mx?: Record<string, { exchange: string; priority: number }[]>; txt?: Record<string, string[][]>; cname?: Record<string, string[]> };
const dns: Resolver = {
  resolveMx: async n => { const r = zone.mx?.[n]; if (!r) throw Object.assign(new Error("nf"), { code: "ENOTFOUND" }); return r; },
  resolveTxt: async n => { const r = zone.txt?.[n]; if (!r) throw Object.assign(new Error("nf"), { code: "ENOTFOUND" }); return r; },
};
const verifiedZone = (token: string) => ({ mx: { "zetca.pro": [{ exchange: MX, priority: 10 }] }, txt: { "_mactidar.zetca.pro": [[`mactidar-verify=${token}`]], "zetca.pro": [["v=spf1 include:amazonses.com ~all"]] } });

beforeEach(() => {
  ddb.reset(); ses.reset(); s3.reset(); removed = []; zone = {};
  ses.on(SendEmailCommand).resolves({}); ses.on(DeleteEmailIdentityCommand).resolves({});
});

const api = () => createHandler({
  ddb: DynamoDBDocumentClient.from(new DynamoDBClient({})), s3: new S3Client({}), ses: new SESv2Client({}), users, dns,
  account: async u => accounts[u] ? { ...accounts[u]!, emailVerified: true, givenName: "Chi", familyName: "Eze" } : null,
  presign: async () => "https://signed.example/preview",
  presignPost: async (_c, p) => ({ url: `https://${p.bucket}.s3.af-south-1.amazonaws.com/`, fields: { key: p.key, "Content-Type": p.contentType } }),
  config: { table: "t", bucket: "b", configurationSet: "c", localDomains: ["mactidar.com"], region: "af-south-1", signupDomain: "mactidar.com", brandBucket: "brand", brandUrl: "https://cdn.example" },
});
const call = async (routeKey: string, o: { username?: string; body?: unknown; params?: Record<string, string> } = {}) => {
  const username = o.username ?? "ceo@zetca.pro";
  const r = await api()({ routeKey, pathParameters: o.params, body: o.body === undefined ? undefined : JSON.stringify(o.body), isBase64Encoded: false,
    requestContext: { authorizer: { jwt: { claims: { sub: accounts[username]!.sub, username }, scopes: [] } } } } as unknown as APIGatewayProxyEventV2WithJWTAuthorizer);
  return { status: r.statusCode!, body: JSON.parse(r.body as string) };
};

const claim = (over: Partial<ClaimItem> = {}): ClaimItem => ({ pk: "DOMAIN#zetca.pro", sk: "CLAIM#sub-ceo", type: "claim", domain: "zetca.pro", ownerSub: "sub-ceo", ownerAddress: "ceo@zetca.pro",
  displayName: "Zetca", token: "t-ceo", dkimTokens: TOKENS, checks: NO_CLAIM_CHECKS, createdAt: new Date().toISOString(), gsi1pk: "DOMAINS#sub-ceo", gsi1sk: "zetca.pro", gsi2pk: "CLAIMS", gsi2sk: "zetca.pro#sub-ceo", ...over });
const squatter = claim({ sk: "CLAIM#sub-squat", ownerSub: "sub-squat", ownerAddress: "squat@zetca.pro", token: "t-squat", gsi1pk: "DOMAINS#sub-squat" });

/** Table contents by "pk|sk"; queries on the domain's partition filter by sort-key prefix. */
function table(items: Record<string, unknown>) {
  ddb.on(GetCommand).callsFake(i => ({ Item: items[`${i.Key.pk}|${i.Key.sk}`] }));
  ddb.on(QueryCommand).callsFake(i => {
    const v = i.ExpressionAttributeValues ?? {};
    if (v[":p"] === "CLAIMS") return { Items: Object.values(items).filter(x => (x as ClaimItem).type === "claim") };
    const prefix = v[":c"] ?? v[":s"];
    if (v[":p"] && prefix) return { Items: Object.entries(items).filter(([k]) => k.startsWith(`${v[":p"]}|${prefix}`)).map(([, x]) => x) };
    return { Items: [], Count: 0 };
  });
}

describe("Business accounts connect their own domain", () => {
  it("only the domain their address is on, and only one", async () => {
    table({});
    expect((await call("POST /v1/domains", { body: { domain: "other.com" } })).body.error).toMatch(/only connect zetca\.pro/);
    ddb.on(QueryCommand).resolves({ Count: 1 });
    expect((await call("POST /v1/domains", { body: { domain: "zetca.pro" } })).status).toBe(409);
  });
  it("lists the claim with its ownership record and says which domain the account is for", async () => {
    ddb.on(QueryCommand).resolves({ Items: [claim()] });
    const r = await call("GET /v1/domains");
    expect(r.body).toMatchObject({ limit: 1, businessDomain: "zetca.pro", domains: [{ domain: "zetca.pro", status: "pending", ownAddress: "ceo@zetca.pro", checks: { ownership: false } }] });
    expect(r.body.domains[0].records[0]).toMatchObject({ purpose: "Ownership", value: "mactidar-verify=t-ceo" });
  });
});

describe("Verify now on a claim", () => {
  it("stays pending without the ownership record, even when DKIM and MX pass", async () => {
    table({ "DOMAIN#zetca.pro|CLAIM#sub-ceo": claim() });
    ddb.on(PutCommand).resolves({});
    ses.on(GetEmailIdentityCommand).resolves({ DkimAttributes: { Status: "SUCCESS" } });
    zone = { ...verifiedZone("someone-else") };
    const r = await call("POST /v1/domains/{domain}/check", { params: { domain: "zetca.pro" } });
    expect(r.body).toMatchObject({ status: "pending", checks: { ownership: false, dkim: true, mx: true } });
    expect(ddb.commandCalls(TransactWriteCommand)).toHaveLength(0);
  });

  it("wins with the ownership record: becomes the domain, adds the owner's own address, removes the other claims and sign-ups", async () => {
    table({
      "DOMAIN#zetca.pro|CLAIM#sub-ceo": claim({ pendingLogoKey: "uploads/zetca.pro/sub-ceo/abc.png" }),
      "DOMAIN#zetca.pro|CLAIM#sub-squat": squatter,
      "DOMAIN#zetca.pro|SIGNUP#ceo@zetca.pro": { pk: "DOMAIN#zetca.pro", sk: "SIGNUP#ceo@zetca.pro", type: "signup", address: "ceo@zetca.pro" },
      "DOMAIN#zetca.pro|SIGNUP#squat@zetca.pro": { pk: "DOMAIN#zetca.pro", sk: "SIGNUP#squat@zetca.pro", type: "signup", address: "squat@zetca.pro" },
    });
    ddb.on(TransactWriteCommand).resolves({}); ddb.on(DeleteCommand).resolves({});
    s3.on(CopyObjectCommand).resolves({}); s3.on(DeleteObjectCommand).resolves({});
    ses.on(GetEmailIdentityCommand).resolves({ DkimAttributes: { Status: "SUCCESS" } });
    zone = verifiedZone("t-ceo");
    const r = await call("POST /v1/domains/{domain}/check", { params: { domain: "zetca.pro" } });
    expect(r.body).toMatchObject({ status: "active", checks: { ownership: true }, ownAddress: "ceo@zetca.pro", logoUrl: expect.stringMatching(/^https:\/\/cdn\.example\/logos\/zetca\.pro\/[0-9a-f]{24}\.png$/) });

    const tx = ddb.commandCalls(TransactWriteCommand)[0]!.args[0].input.TransactItems!;
    expect(tx[0]!.Put).toMatchObject({ ConditionExpression: "attribute_not_exists(pk)", Item: { sk: "META", type: "domain", status: "active", ownerSub: "sub-ceo", gsi2pk: "DOMAINS" } });
    expect(tx[1]!.Delete!.Key).toEqual({ pk: "DOMAIN#zetca.pro", sk: "CLAIM#sub-ceo" });
    expect((tx[2]!.Put!.Item as PersonItem)).toMatchObject({ sk: "PERSON#ceo@zetca.pro", address: "ceo@zetca.pro", backupEmail: "ceo.backup@gmail.com", status: "invited" });
    expect(s3.commandCalls(CopyObjectCommand)[0]!.args[0].input).toMatchObject({ Bucket: "brand", CopySource: "brand/uploads%2Fzetca.pro%2Fsub-ceo%2Fabc.png", ContentType: "image/png" });

    // The squatter's claim and account go; the winner's account stays.
    expect(ddb.commandCalls(DeleteCommand).map(c => c.args[0].input.Key)).toEqual(expect.arrayContaining([{ pk: "DOMAIN#zetca.pro", sk: "CLAIM#sub-squat" }, { pk: "DOMAIN#zetca.pro", sk: "SIGNUP#squat@zetca.pro" }, { pk: "DOMAIN#zetca.pro", sk: "SIGNUP#ceo@zetca.pro" }]));
    expect(removed).toContain("squat@zetca.pro");
    expect(removed).not.toContain("ceo@zetca.pro");
    // The SES identity is now the domain's: never deleted while it's verified.
    expect(ses.commandCalls(DeleteEmailIdentityCommand)).toHaveLength(0);
    const sent = await Promise.all(ses.commandCalls(SendEmailCommand).map(async c => [c.args[0].input.Destination?.ToAddresses?.[0], (await sentEmail(c.args[0].input)).subject]));
    expect(sent).toEqual(expect.arrayContaining([["squat@gmail.com", "zetca.pro was verified by someone else"], ["ceo.backup@gmail.com", "zetca.pro is live on Mac Tidar Mail"]]));
  });

  it("loses when someone else's claim became the domain first", async () => {
    table({ "DOMAIN#zetca.pro|CLAIM#sub-ceo": claim() });
    ddb.on(TransactWriteCommand).rejects(Object.assign(new (await import("@aws-sdk/client-dynamodb")).TransactionCanceledException({ message: "x", $metadata: {} }), { CancellationReasons: [{ Code: "ConditionalCheckFailed" }, { Code: "None" }] }));
    ddb.on(DeleteCommand).resolves({});
    ses.on(GetEmailIdentityCommand).resolves({ DkimAttributes: { Status: "SUCCESS" } });
    zone = verifiedZone("t-ceo");
    expect((await call("POST /v1/domains/{domain}/check", { params: { domain: "zetca.pro" } })).status).toBe(404);
    expect(removed).toEqual(["ceo@zetca.pro"]);
  });
});

describe("the 15-minute check", () => {
  it("releases expired claims (and their Business account), reminds after a day, warns after two", async () => {
    const ago = (days: number) => new Date(Date.now() - days * 86400_000).toISOString();
    table({
      "DOMAIN#zetca.pro|CLAIM#sub-ceo": claim({ createdAt: ago(3.1) }),
      "DOMAIN#late.com|CLAIM#sub-ada": claim({ pk: "DOMAIN#late.com", sk: "CLAIM#sub-ada", domain: "late.com", ownerSub: "sub-ada", ownerAddress: "ada@mactidar.com", createdAt: ago(1.2) }),
      "DOMAIN#later.com|CLAIM#sub-ada": claim({ pk: "DOMAIN#later.com", sk: "CLAIM#sub-ada", domain: "later.com", ownerSub: "sub-ada", ownerAddress: "ada@mactidar.com", createdAt: ago(2.2), remindedAt: ago(1) }),
    });
    ddb.on(DeleteCommand).resolves({}); ddb.on(PutCommand).resolves({}); ddb.on(UpdateCommand).resolves({});
    ses.on(GetEmailIdentityCommand).resolves({ DkimAttributes: { Status: "PENDING" } });
    expect(await api().checkAllClaims()).toEqual({ checked: 2, verified: 0, released: 1, reminded: 2, failed: 0, skipped: 0 });
    expect(removed).toEqual(["ceo@zetca.pro"]);
    const mails = await Promise.all(ses.commandCalls(SendEmailCommand).map(c => sentEmail(c.args[0].input)));
    const subjects = mails.map(m => m.subject);
    expect([...subjects].sort()).toEqual(["late.com is waiting for its DNS records", "later.com will be released tomorrow", "zetca.pro was released"]);
    for (const m of mails) { expect(linksOnlyTo(m, ["mail.mactidar.com"])).toEqual([]); expect(m.text).toContain("will never ask for your password"); }
    expect(mails.find(m => m.subject === "late.com is waiting for its DNS records")!.html).toContain('href="https://mail.mactidar.com/business/"');
  });
});

describe("company logos", () => {
  it("hands out an upload form for raster images only", async () => {
    table({ "DOMAIN#zetca.pro|CLAIM#sub-ceo": claim() });
    expect((await call("POST /v1/domains/{domain}/logo", { params: { domain: "zetca.pro" }, body: { contentType: "image/svg+xml" } })).status).toBe(400);
    const r = await call("POST /v1/domains/{domain}/logo", { params: { domain: "zetca.pro" }, body: { contentType: "image/png" } });
    expect(r.body).toMatchObject({ url: "https://brand.s3.af-south-1.amazonaws.com/", key: expect.stringMatching(/^uploads\/zetca\.pro\/sub-ceo\/[0-9a-f]{24}\.png$/), maxBytes: 1048576 });
  });
  it("keeps a pending domain's logo private, and refuses uploads that aren't what they claim", async () => {
    table({ "DOMAIN#zetca.pro|CLAIM#sub-ceo": claim() });
    ddb.on(UpdateCommand).resolves({}); s3.on(DeleteObjectCommand).resolves({});
    const key = "uploads/zetca.pro/sub-ceo/0123456789abcdef01234567.png";
    s3.on(HeadObjectCommand).resolves({ ContentLength: 2000, ContentType: "image/png" });
    const r = await call("PUT /v1/domains/{domain}/logo", { params: { domain: "zetca.pro" }, body: { key } });
    expect(r.body.logoUrl).toBe("https://signed.example/preview");
    expect(ddb.commandCalls(UpdateCommand)[0]!.args[0].input).toMatchObject({ UpdateExpression: "SET pendingLogoKey = :k", ExpressionAttributeValues: { ":k": key } });
    expect(s3.commandCalls(CopyObjectCommand)).toHaveLength(0);

    s3.on(HeadObjectCommand).resolves({ ContentLength: 2000, ContentType: "text/html" });
    expect((await call("PUT /v1/domains/{domain}/logo", { params: { domain: "zetca.pro" }, body: { key } })).status).toBe(400);
    expect((await call("PUT /v1/domains/{domain}/logo", { params: { domain: "zetca.pro" }, body: { key: "uploads/zetca.pro/sub-other/0123456789abcdef01234567.png" } })).status).toBe(400);
  });
  it("publishes a verified domain's logo and shows it with the owner's mailboxes", async () => {
    const d: DomainItem = { pk: "DOMAIN#zetca.pro", sk: "META", type: "domain", domain: "zetca.pro", ownerSub: "sub-ceo", ownerAddress: "ceo@zetca.pro", displayName: "Zetca", status: "active",
      dkimTokens: TOKENS, checks: { dkim: true, mx: true, spf: true, dmarc: true }, createdAt: "x", logoKey: "logos/zetca.pro/old.png", gsi1pk: "DOMAINS#sub-ceo", gsi1sk: "zetca.pro", gsi2pk: "DOMAINS", gsi2sk: "zetca.pro" };
    table({ "DOMAIN#zetca.pro|META": d });
    ddb.on(UpdateCommand).resolves({}); s3.on(CopyObjectCommand).resolves({}); s3.on(DeleteObjectCommand).resolves({});
    s3.on(HeadObjectCommand).resolves({ ContentLength: 2000, ContentType: "image/webp" });
    const r = await call("PUT /v1/domains/{domain}/logo", { params: { domain: "zetca.pro" }, body: { key: "uploads/zetca.pro/sub-ceo/0123456789abcdef01234567.webp" } });
    expect(r.body.logoUrl).toMatch(/^https:\/\/cdn\.example\/logos\/zetca\.pro\/[0-9a-f]{24}\.webp$/);
    expect(s3.commandCalls(DeleteObjectCommand).map(c => c.args[0].input.Key)).toEqual(["uploads/zetca.pro/sub-ceo/0123456789abcdef01234567.webp", "logos/zetca.pro/old.png"]);

    ddb.on(QueryCommand).resolves({ Items: [{ pk: "MAILBOX#ceo@zetca.pro", sk: "META", address: "ceo@zetca.pro", ownerSub: "sub-ceo", displayName: "Chi Eze", status: "active" }] });
    expect((await call("GET /v1/mailboxes")).body.mailboxes[0].brand).toEqual({ name: "Zetca", logoUrl: "https://cdn.example/logos/zetca.pro/old.png" });
  });
});

describe("the owner's own address on their domain", () => {
  const d: DomainItem = { pk: "DOMAIN#zetca.pro", sk: "META", type: "domain", domain: "zetca.pro", ownerSub: "sub-ceo", ownerAddress: "ceo@zetca.pro", displayName: "Zetca", status: "active",
    dkimTokens: TOKENS, checks: { dkim: true, mx: true, spf: true, dmarc: true }, createdAt: "x", gsi1pk: "DOMAINS#sub-ceo", gsi1sk: "zetca.pro", gsi2pk: "DOMAINS", gsi2sk: "zetca.pro" };
  const me: PersonItem = { pk: "DOMAIN#zetca.pro", sk: "PERSON#ceo@zetca.pro", type: "person", address: "ceo@zetca.pro", domain: "zetca.pro", givenName: "Chi", familyName: "Eze", backupEmail: "c@gmail.com", status: "active", createdAt: "x" };
  it("can't be removed, and the domain can't be disconnected under it", async () => {
    table({ "DOMAIN#zetca.pro|META": d, "DOMAIN#zetca.pro|PERSON#ceo@zetca.pro": me });
    expect((await call("DELETE /v1/domains/{domain}/people/{address}", { params: { domain: "zetca.pro", address: "ceo@zetca.pro" } })).status).toBe(409);
    expect((await call("DELETE /v1/domains/{domain}", { params: { domain: "zetca.pro" } })).status).toBe(409);
    expect(removed).toEqual([]);
    const list = await call("GET /v1/domains/{domain}/people", { params: { domain: "zetca.pro" } });
    expect(list.body.people[0]).toMatchObject({ address: "ceo@zetca.pro", owner: true });
  });
});

describe("Business sign-up check (pre-sign-up trigger)", () => {
  const auth = () => createAuth({ ddb: DynamoDBDocumentClient.from(new DynamoDBClient({})), cognito: new CognitoIdentityProviderClient({}), config: { table: "t", signupDomain: "mactidar.com", localDomains: ["mactidar.com"] } });
  const pre = (userName: string, attrs: Record<string, string> = { email: "chi@gmail.com", given_name: "Chi", family_name: "Eze" }) =>
    ({ triggerSource: "PreSignUp_SignUp", userName, request: { userAttributes: attrs }, response: {} }) as unknown as PreSignUpTriggerEvent;

  it("accepts an address on an unverified company domain and records the sign-up", async () => {
    table({}); ddb.on(PutCommand).resolves({});
    await expect(auth()(pre("ceo@zetca.pro"))).resolves.toBeTruthy();
    expect(ddb.commandCalls(PutCommand)[0]!.args[0].input.Item).toMatchObject({ pk: "DOMAIN#zetca.pro", sk: "SIGNUP#ceo@zetca.pro", type: "signup", gsi2pk: "SIGNUPS" });
    expect(ddb.commandCalls(PutCommand)[0]!.args[0].input.Item).not.toHaveProperty("expiresAt"); // it must outlive the account
  });
  it("refuses providers, malformed addresses, a backup email on the same domain and extra fields", async () => {
    table({}); ddb.on(PutCommand).resolves({});
    await expect(auth()(pre("ceo@gmail.com"))).rejects.toThrow("company's domain");
    await expect(auth()(pre("c@zetca.pro"))).rejects.toThrow("company's domain");
    await expect(auth()(pre("ceo@zetca.pro", { email: "me@zetca.pro", given_name: "Chi", family_name: "Eze" }))).rejects.toThrow("somewhere else");
    await expect(auth()(pre("ceo@zetca.pro", { email: "chi@gmail.com", given_name: "Chi", family_name: "Eze", birthdate: "2000-01-01" }))).rejects.toThrow("Unexpected");
    expect(ddb.commandCalls(PutCommand)).toHaveLength(0);
  });
  it("refuses an address that's taken and a domain with too many sign-ups in progress", async () => {
    table({ "MAILBOX#ceo@zetca.pro|META": { status: "active" } });
    await expect(auth()(pre("ceo@zetca.pro"))).rejects.toThrow("taken");
    const fresh = { createdAt: new Date().toISOString(), checks: NO_CLAIM_CHECKS };
    table({});
    ddb.on(QueryCommand).callsFake(i => i.IndexName === "gsi1" ? { Count: 0 } : { Items: Array.from({ length: 25 }, () => fresh) });
    await expect(auth()(pre("ceo@zetca.pro"))).rejects.toThrow("Too many");
  });
  it("doesn't let stale setups (no DNS progress after a day) block a new sign-up", async () => {
    table({}); ddb.on(PutCommand).resolves({});
    const stale = { createdAt: new Date(Date.now() - 2 * 86400_000).toISOString(), checks: NO_CLAIM_CHECKS };
    ddb.on(QueryCommand).callsFake(i => i.IndexName === "gsi1" ? { Count: 0 } : { Items: Array.from({ length: 25 }, () => stale) });
    await expect(auth()(pre("ceo@zetca.pro"))).resolves.toBeTruthy();
    expect(ddb.commandCalls(PutCommand)[0]!.args[0].input.Item).toMatchObject({ email: "chi@gmail.com", gsi1pk: "SIGNUPEMAIL#chi@gmail.com", gsi2pk: "SIGNUPS" });
  });
  it("limits Business sign-ups in progress per backup email", async () => {
    table({}); ddb.on(PutCommand).resolves({});
    ddb.on(QueryCommand).callsFake(i => i.IndexName === "gsi1" ? { Count: 3 } : { Items: [] });
    await expect(auth()(pre("ceo@zetca.pro"))).rejects.toThrow("already used for 3 business sign-ups");
    expect(ddb.commandCalls(PutCommand)).toHaveLength(0);
  });
});

describe("claim loopholes", () => {
  it("a full domain makes way by displacing its oldest stale setup, never one with DNS progress", async () => {
    const day = 86400_000, at = (ms: number) => new Date(Date.now() - ms).toISOString();
    const others = Array.from({ length: 24 }, (_, i) => claim({ sk: `CLAIM#sub-${i}`, ownerSub: `sub-${i}`, ownerAddress: `p${i}@mactidar.com`, createdAt: at(2 * day), checks: { ...NO_CLAIM_CHECKS, mx: true } }));
    const stale = claim({ sk: "CLAIM#sub-squat", ownerSub: "sub-squat", ownerAddress: "squat@zetca.pro", createdAt: at(2 * day) });
    const items: Record<string, unknown> = Object.fromEntries([...others, stale].map(c => [`DOMAIN#zetca.pro|${c.sk}`, c]));
    table(items);
    ddb.on(QueryCommand).callsFake(i => i.IndexName === "gsi1" ? { Count: 0 } : { Items: Object.values(items) });
    ddb.on(PutCommand).resolves({}); ddb.on(DeleteCommand).resolves({});
    ses.on(CreateEmailIdentityCommand).rejects(Object.assign(new Error("exists"), { name: "AlreadyExistsException" }));
    ses.on(GetEmailIdentityCommand).resolves({ DkimAttributes: { Tokens: TOKENS, Status: "PENDING" } });
    const r = await call("POST /v1/domains", { body: { domain: "zetca.pro" } });
    expect(r.status).toBe(201);
    expect(ddb.commandCalls(DeleteCommand).map(c => c.args[0].input.Key)).toContainEqual({ pk: "DOMAIN#zetca.pro", sk: "CLAIM#sub-squat" });
    expect(removed).toContain("squat@zetca.pro");
    // All 25 have progress: nobody is displaced.
    for (const k of Object.keys(items)) (items[k] as ClaimItem).checks = { ...NO_CLAIM_CHECKS, ownership: true };
    ddb.resetHistory(); removed = [];
    expect((await call("POST /v1/domains", { body: { domain: "zetca.pro" } })).status).toBe(409);
    expect(removed).toEqual([]);
  });
  it("removes Business sign-ups that never set up their domain, keeps ones still setting up or now on a verified domain", async () => {
    const old = new Date(Date.now() - 4 * 86400_000).toISOString();
    const signups = [
      { pk: "DOMAIN#gone.com", sk: "SIGNUP#ceo@gone.com", type: "signup", address: "ceo@gone.com", createdAt: old },
      { pk: "DOMAIN#zetca.pro", sk: "SIGNUP#ceo@zetca.pro", type: "signup", address: "ceo@zetca.pro", createdAt: old },
      { pk: "DOMAIN#team.com", sk: "SIGNUP#me@team.com", type: "signup", address: "me@team.com", createdAt: old },
      { pk: "DOMAIN#new.com", sk: "SIGNUP#me@new.com", type: "signup", address: "me@new.com", createdAt: new Date().toISOString() },
    ];
    ddb.on(QueryCommand).callsFake(i => {
      const v = i.ExpressionAttributeValues ?? {};
      if (v[":p"] === "SIGNUPS") return { Items: signups };
      if (v[":p"] === "DOMAIN#zetca.pro" && v[":c"] === "CLAIM#") return { Items: [claim()] };
      return { Items: [] };
    });
    ddb.on(GetCommand).callsFake(i => ({ Item: i.Key.sk === "PERSON#me@team.com" ? { address: "me@team.com" } : undefined }));
    ddb.on(DeleteCommand).resolves({});
    const r = await api().cleanUp();
    expect(r.abandoned).toBe(1);
    expect(removed).toEqual(["ceo@gone.com"]);
    expect(ddb.commandCalls(DeleteCommand).map(c => c.args[0].input.Key!.sk).sort()).toEqual(["SIGNUP#ceo@gone.com", "SIGNUP#me@team.com"]);
  });
});

describe("public brand lookup (sign-in screen)", () => {
  const d: DomainItem = { pk: "DOMAIN#zetca.pro", sk: "META", type: "domain", domain: "zetca.pro", ownerSub: "sub-ceo", ownerAddress: "ceo@zetca.pro", displayName: "Zetca", status: "active",
    dkimTokens: TOKENS, checks: { dkim: true, mx: true, spf: true, dmarc: true }, createdAt: "x", logoKey: "logos/zetca.pro/0123456789abcdef01234567.png", gsi1pk: "DOMAINS#sub-ceo", gsi1sk: "zetca.pro", gsi2pk: "DOMAINS", gsi2sk: "zetca.pro" };
  const lookup = async (domain: string) => {
    const r = await api()({ routeKey: "GET /v1/brand", queryStringParameters: { domain }, requestContext: {} } as unknown as APIGatewayProxyEventV2WithJWTAuthorizer);
    return { status: r.statusCode!, body: JSON.parse(r.body as string) };
  };
  it("answers without sign-in for verified domains only, with nothing private", async () => {
    table({ "DOMAIN#zetca.pro|META": d });
    expect(await lookup("Zetca.pro")).toEqual({ status: 200, body: { domain: "zetca.pro", name: "Zetca", logoUrl: "https://cdn.example/logos/zetca.pro/0123456789abcdef01234567.png" } });
    table({ "DOMAIN#zetca.pro|META": { ...d, status: "pending" } });
    expect((await lookup("zetca.pro")).status).toBe(404);
    table({});
    expect((await lookup("nobody.com")).status).toBe(404);
    expect((await lookup("not a domain")).status).toBe(404);
  });
});

describe("invite email", () => {
  it("shows the company's logo from our CDN, and nothing else", async () => {
    const d = { domain: "zetca.pro", displayName: "Zetca & Co", status: "active", logoKey: "logos/zetca.pro/0123456789abcdef01234567.png" };
    const auth = (brandUrl?: string) => createAuth({ ddb: DynamoDBDocumentClient.from(new DynamoDBClient({})), cognito: new CognitoIdentityProviderClient({}), config: { table: "t", signupDomain: "mactidar.com", localDomains: ["mactidar.com"], brandUrl } });
    const ev = () => ({ triggerSource: "CustomMessage_AdminCreateUser", userName: "ana@zetca.pro", request: { codeParameter: "{####}", usernameParameter: "{username}" }, response: {} }) as never;
    table({ "DOMAIN#zetca.pro|META": d });
    const out = await auth("https://cdn.example")(ev()) as { response: { emailMessage: string } };
    expect(out.response.emailMessage).toContain('<img src="https://cdn.example/logos/zetca.pro/0123456789abcdef01234567.png"');
    expect(out.response.emailMessage).toContain("Zetca &amp; Co");
    table({ "DOMAIN#zetca.pro|META": { ...d, logoKey: "logos/zetca.pro/x.svg\" onerror=\"alert(1)" } });
    expect(((await auth("https://cdn.example")(ev())) as { response: { emailMessage: string } }).response.emailMessage).not.toContain("onerror");
  });
});

describe("company web address (mail.<domain>)", () => {
  const d: DomainItem = { pk: "DOMAIN#zetca.pro", sk: "META", type: "domain", domain: "zetca.pro", ownerSub: "sub-ceo", ownerAddress: "ceo@zetca.pro", displayName: "Zetca", status: "active",
    dkimTokens: TOKENS, checks: { dkim: true, mx: true, spf: true, dmarc: true }, createdAt: "x", gsi1pk: "DOMAINS#sub-ceo", gsi1sk: "zetca.pro", gsi2pk: "DOMAINS", gsi2sk: "zetca.pro" };
  let created: string[], disabled: string[], status = { active: false, certificate: "pending-validation" as string | null, attached: false };
  const webHosts: WebHosts = {
    routingEndpoint: "d111.cloudfront.net",
    create: async host => { created.push(host); return { tenantId: "dt-1" }; },
    status: async () => status,
    disable: async id => { disabled.push(id); },
    remove: async () => true,
  };
  const webApi = () => createHandler({
    ddb: DynamoDBDocumentClient.from(new DynamoDBClient({})), s3: new S3Client({}), ses: new SESv2Client({}), users, webHosts,
    dns: { ...dns, resolveCname: async (n: string) => { if (n === "mail.zetca.pro" && zone.cname?.[n]) return zone.cname[n]!; throw Object.assign(new Error("nf"), { code: "ENOTFOUND" }); } },
    account: async u => accounts[u] ? { ...accounts[u]!, emailVerified: true, givenName: "Chi", familyName: "Eze" } : null,
    config: { table: "t", bucket: "b", configurationSet: "c", localDomains: ["mactidar.com"], region: "af-south-1", signupDomain: "mactidar.com" },
  });
  const webCall = async (routeKey: string) => {
    const r = await webApi()({ routeKey, pathParameters: { domain: "zetca.pro" }, isBase64Encoded: false,
      requestContext: { authorizer: { jwt: { claims: { sub: "sub-ceo", username: "ceo@zetca.pro" }, scopes: [] } } } } as unknown as APIGatewayProxyEventV2WithJWTAuthorizer);
    return { status: r.statusCode!, body: JSON.parse(r.body as string) };
  };
  beforeEach(() => { created = []; disabled = []; status = { active: false, certificate: "pending-validation", attached: false }; });

  it("lists the optional mail CNAME with the other records, and sets it up only once verified and in place", async () => {
    table({ "DOMAIN#zetca.pro|META": d }); ddb.on(UpdateCommand).resolves({}); ddb.on(PutCommand).resolves({});
    ses.on(GetEmailIdentityCommand).resolves({ DkimAttributes: { Status: "SUCCESS" } });
    zone = verifiedZone("t");
    // Verified, but no mail CNAME yet: nothing is created, and the record is in the list as optional.
    let r = await webCall("POST /v1/domains/{domain}/check");
    expect(created).toEqual([]);
    expect(r.body.records.at(-1)).toMatchObject({ purpose: "Web address", type: "CNAME", host: "mail", value: "d111.cloudfront.net", check: "web" });
    expect(r.body.web).toMatchObject({ enabled: false });
    expect((await webCall("POST /v1/domains/{domain}/web")).body.error).toMatch(/Add the CNAME record for mail\.zetca\.pro first/);
    // The CNAME appears: the next check sets the web address up by itself (CloudFront needs it in place first).
    zone = { ...verifiedZone("t"), cname: { "mail.zetca.pro": ["d111.cloudfront.net."] } } as typeof zone;
    r = await webCall("POST /v1/domains/{domain}/check");
    expect(created).toEqual(["mail.zetca.pro"]);
    expect(r.body.web).toMatchObject({ host: "mail.zetca.pro", enabled: true, status: "pending" });
  });

  it("never sets up a pending domain's web address, even with the CNAME in place", async () => {
    table({ "DOMAIN#zetca.pro|META": { ...d, status: "pending" } });
    expect((await webCall("POST /v1/domains/{domain}/web")).status).toBe(409);
    expect(created).toEqual([]);
  });

  it("stays off after the owner turns it off, until the CNAME is removed", async () => {
    table({ "DOMAIN#zetca.pro|META": { ...d, webOff: true } }); ddb.on(UpdateCommand).resolves({}); ddb.on(PutCommand).resolves({});
    ses.on(GetEmailIdentityCommand).resolves({ DkimAttributes: { Status: "SUCCESS" } });
    zone = { ...verifiedZone("t"), cname: { "mail.zetca.pro": ["d111.cloudfront.net."] } } as typeof zone;
    await webCall("POST /v1/domains/{domain}/check");
    expect(created).toEqual([]);
    zone = verifiedZone("t");
    await webCall("POST /v1/domains/{domain}/check");
    expect(ddb.commandCalls(UpdateCommand).some(c => c.args[0].input.UpdateExpression === "REMOVE webOff")).toBe(true);
  });

  it("goes live once the CNAME points at us and the certificate is issued, and tells the owner", async () => {
    const webHost = { host: "mail.zetca.pro", tenantId: "dt-1", status: "pending" as const, dns: false, certificate: null, createdAt: "x" };
    table({ "DOMAIN#zetca.pro|META": { ...d, webHost } }); ddb.on(UpdateCommand).resolves({}); ddb.on(PutCommand).resolves({});
    ses.on(GetEmailIdentityCommand).resolves({ DkimAttributes: { Status: "SUCCESS" } });
    zone = { ...verifiedZone("t"), cname: { "mail.zetca.pro": ["d111.cloudfront.net."] } } as typeof zone;
    status = { active: true, certificate: "issued", attached: true };
    const r = await webCall("POST /v1/domains/{domain}/check");
    expect(r.body.web).toMatchObject({ dns: true, certificate: "issued", status: "active" });
    const mails = await Promise.all(ses.commandCalls(SendEmailCommand).map(c => sentEmail(c.args[0].input)));
    expect(mails.map(m => m.subject)).toContain("mail.zetca.pro is ready");
  });

  it("turning it off disables the CloudFront tenant and queues its deletion", async () => {
    const webHost = { host: "mail.zetca.pro", tenantId: "dt-1", status: "active" as const, dns: true, certificate: "issued", createdAt: "x" };
    table({ "DOMAIN#zetca.pro|META": { ...d, webHost } }); ddb.on(UpdateCommand).resolves({}); ddb.on(PutCommand).resolves({});
    const r = await webCall("DELETE /v1/domains/{domain}/web");
    expect(r.body.web).toMatchObject({ enabled: false });
    expect(disabled).toEqual(["dt-1"]);
    expect(ddb.commandCalls(PutCommand)[0]!.args[0].input.Item).toMatchObject({ pk: "TENANTPURGE#dt-1", gsi2pk: "TENANTPURGES" });
    expect(ddb.commandCalls(UpdateCommand).at(-1)!.args[0].input.UpdateExpression).toBe("REMOVE webHost SET webOff = :t");
  });
});
