// Accounts and mailboxes on company domains, run end to end against an in-memory table that
// enforces the conditions on writes: who may open an address, how many invites go out, and what
// still works while a domain's sending is paused.
import { ConditionalCheckFailedException, DynamoDBClient, TransactionCanceledException } from "@aws-sdk/client-dynamodb";
import { DeleteCommand, DynamoDBDocumentClient, GetCommand, PutCommand, QueryCommand, TransactWriteCommand, UpdateCommand } from "@aws-sdk/lib-dynamodb";
import { CognitoIdentityProviderClient } from "@aws-sdk/client-cognito-identity-provider";
import { S3Client } from "@aws-sdk/client-s3";
import { CreateEmailIdentityCommand, DeleteEmailIdentityCommand, GetEmailIdentityCommand, SendEmailCommand, SESv2Client } from "@aws-sdk/client-sesv2";
import { mockClient } from "aws-sdk-client-mock";
import type { APIGatewayProxyEventV2WithJWTAuthorizer, CustomMessageTriggerEvent, PreSignUpTriggerEvent, SNSEvent } from "aws-lambda";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createHandler, type UserAdmin } from "../../src/api/handler";
import { createHandler as createAuth } from "../../src/auth/handler";
import { createHandler as createEvents } from "../../src/ses-events/handler";
import { domainDirectory, MAX_INVITES_PER_DAY, type DomainItem, type Resolver } from "../../src/shared/domains";
import { sentEmail } from "../helpers";

type Row = Record<string, unknown>;
interface Write { Key?: Row; Item?: Row; ConditionExpression?: string; UpdateExpression?: string; ExpressionAttributeNames?: Record<string, string>; ExpressionAttributeValues?: Row }

const ddb = mockClient(DynamoDBDocumentClient), ses = mockClient(SESv2Client);
const DAY = 86400_000, DOMAIN = "victim.com", INFO = "info@victim.com";
const P = { domain: DOMAIN };
let rows: Map<string, Row>, accounts: Map<string, { sub: string; email: string }>, invites: string[], failRemoving: boolean, zone: string | null, nextSub: number;
/** Runs while Cognito is creating an invited account. */
let duringInvite: (() => Promise<void>) | undefined;
/** Runs while a domain's own nameservers are answering a check, and whether its MX is still there. */
let duringDns: (() => Promise<void>) | undefined, mxInPlace: boolean;

const id = (k: Row) => `${k.pk}|${k.sk}`;
/** Evaluates the small part of DynamoDB's condition language these handlers use. */
function holds(w: Write, row: Row | undefined): boolean {
  if (!w.ConditionExpression) return true;
  const attr = (n: string) => row?.[w.ExpressionAttributeNames?.[n] ?? n], value = (v: string) => w.ExpressionAttributeValues?.[v];
  const one = (raw: string): boolean => {
    const c = raw.trim();
    const fn = /^attribute_(not_)?exists\(([#\w]+)\)$/.exec(c);
    if (fn) return (attr(fn[2]!) !== undefined) !== !!fn[1];
    const op = /^([#\w]+) (=|<|<=) (:\w+)$/.exec(c);
    if (!op) throw new Error(`Unsupported condition: ${c}`);
    const a = attr(op[1]!) as number, b = value(op[3]!) as number;
    return op[2] === "=" ? a === b : a !== undefined && (op[2] === "<" ? a < b : a <= b);
  };
  return w.ConditionExpression.split(" AND ").every(part => part.replace(/^\((.* OR .*)\)$/, "$1").split(" OR ").some(one));
}
function write(kind: "Put" | "Update" | "Delete", w: Write) {
  const key = id(w.Item ?? w.Key!);
  if (kind === "Put") rows.set(key, { ...w.Item });
  else if (kind === "Delete") rows.delete(key);
  else {
    const row: Row = { ...(rows.get(key) ?? w.Key!) }, name = (n: string) => w.ExpressionAttributeNames?.[n] ?? n;
    for (const [, verb, list] of w.UpdateExpression!.matchAll(/(SET|ADD|REMOVE) (.*?)(?= (?:SET|ADD|REMOVE) |$)/g))
      for (const part of list!.split(", ")) {
        const [n, ...rest] = part.split(" ");
        if (verb === "REMOVE") delete row[name(n!)];
        else if (verb === "ADD") row[name(n!)] = ((row[name(n!)] as number) ?? 0) + (w.ExpressionAttributeValues![rest[0]!] as number);
        else row[name(n!)] = w.ExpressionAttributeValues![rest.at(-1)!];
      }
    rows.set(key, row);
    return { Attributes: row };
  }
  return {};
}
const single = (kind: "Put" | "Update" | "Delete") => (w: Write) => {
  if (!holds(w, rows.get(id(w.Item ?? w.Key!)))) throw new ConditionalCheckFailedException({ message: "no", $metadata: {} });
  return write(kind, w);
};

const client = () => DynamoDBDocumentClient.from(new DynamoDBClient({}));
const auth = () => createAuth({ ddb: client(), cognito: new CognitoIdentityProviderClient({}), config: { table: "t", signupDomain: "mactidar.com", localDomains: ["mactidar.com"] } });
const trigger = (triggerSource: string, userName: string, email: string) => auth()({ triggerSource, userName, request: { userAttributes: { email, given_name: "Ann", family_name: "Lee" } }, response: {} } as unknown as PreSignUpTriggerEvent);
const named = (name: string) => Object.assign(new Error(name), { name });

const users: UserAdmin = {
  async invite(address, p) {
    await trigger("PreSignUp_AdminCreateUser", address, p.email);
    await duringInvite?.();
    if (accounts.has(address)) throw named("UsernameExistsException");
    const sub = `invited-${nextSub++}`;
    accounts.set(address, { sub, email: p.email }); invites.push(p.email);
    return sub;
  },
  resendInvite: async (_a, email) => { invites.push(email); },
  remove: async a => { if (failRemoving) throw named("TooManyRequestsException"); accounts.delete(a); },
};
const dns: Resolver = {
  resolveMx: async () => { await duringDns?.(); if (!mxInPlace) throw Object.assign(new Error("nf"), { code: "ENOTFOUND" }); return [{ exchange: "inbound-smtp.af-south-1.amazonaws.com", priority: 10 }]; },
  resolveTxt: async n => { if (n === `_mactidar.${DOMAIN}` && zone) return [[`mactidar-verify=${zone}`]]; throw Object.assign(new Error("nf"), { code: "ENOTFOUND" }); },
};
const api = () => createHandler({
  ddb: client(), s3: new S3Client({}), ses: new SESv2Client({}), users, dns,
  account: async a => accounts.has(a) ? { ...accounts.get(a)!, emailVerified: true, givenName: "Ann", familyName: "Lee" } : null,
  config: { table: "t", bucket: "b", configurationSet: "c", localDomains: ["mactidar.com"], region: "af-south-1", signupDomain: "mactidar.com" },
});
const call = async (username: string, routeKey: string, body?: unknown, pathParameters: Record<string, string> = P, sub = accounts.get(username)!.sub) => {
  const r = await api()({ routeKey, pathParameters, body: body === undefined ? undefined : JSON.stringify(body), isBase64Encoded: false,
    requestContext: { authorizer: { jwt: { claims: { sub, username }, scopes: [] } } } } as unknown as APIGatewayProxyEventV2WithJWTAuthorizer);
  return { status: r.statusCode!, body: JSON.parse(r.body as string) };
};
async function signUp(address: string, sub: string) { await trigger("PreSignUp_SignUp", address, `${sub}@gmail.com`); accounts.set(address, { sub, email: `${sub}@gmail.com` }); }
const connect = (address: string) => call(address, "POST /v1/domains", { domain: DOMAIN });
const cancel = (address: string) => call(address, "DELETE /v1/domains/{domain}");
const add = (localPart: string, backupEmail = "new@gmail.com") => call("ceo@victim.com", "POST /v1/domains/{domain}/people", { localPart, givenName: "New", familyName: "Person", backupEmail });
const META = `DOMAIN#${DOMAIN}|META`;

/** The real company signs up, proves it controls the DNS, and its domain goes live. */
async function companyJoins() {
  await signUp("ceo@victim.com", "ceo"); await connect("ceo@victim.com");
  zone = rows.get(`DOMAIN#${DOMAIN}|CLAIM#ceo`)!.token as string;
  expect((await call("ceo@victim.com", "POST /v1/domains/{domain}/check")).body.status).toBe("active");
}

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] }); vi.setSystemTime(new Date("2027-01-05T09:00:00Z"));
  rows = new Map(); accounts = new Map(); invites = []; failRemoving = false; zone = null; nextSub = 1; duringInvite = undefined; duringDns = undefined; mxInPlace = true;
  ddb.reset(); ses.reset();
  ddb.on(GetCommand).callsFake(i => ({ Item: rows.get(id(i.Key)) }));
  ddb.on(PutCommand).callsFake(single("Put")); ddb.on(UpdateCommand).callsFake(single("Update")); ddb.on(DeleteCommand).callsFake(single("Delete"));
  ddb.on(TransactWriteCommand).callsFake(i => {
    const ops = (i.TransactItems as Record<"Put" | "Update" | "Delete", Write>[]).map(t => Object.entries(t)[0] as ["Put" | "Update" | "Delete", Write]);
    const ok = ops.map(([, w]) => holds(w, rows.get(id(w.Item ?? w.Key!))));
    if (ok.includes(false)) throw Object.assign(new TransactionCanceledException({ message: "no", $metadata: {} }), { CancellationReasons: ok.map(o => ({ Code: o ? "None" : "ConditionalCheckFailed" })) });
    ops.forEach(([k, w]) => write(k, w));
    return {};
  });
  ddb.on(QueryCommand).callsFake(i => {
    const [pk, prefix] = Object.values(i.ExpressionAttributeValues) as string[], field = i.IndexName ? `${i.IndexName}pk` : "pk";
    const Items = [...rows.values()].filter(r => r[field] === pk && (!prefix || String(r.sk).startsWith(prefix)));
    return { Items, Count: Items.length };
  });
  ses.on(CreateEmailIdentityCommand).resolves({ DkimAttributes: { Tokens: ["a", "b", "c"] } });
  ses.on(GetEmailIdentityCommand).resolves({ DkimAttributes: { Status: "SUCCESS", Tokens: ["a", "b", "c"] } });
  ses.on(DeleteEmailIdentityCommand).resolves({}); ses.on(SendEmailCommand).resolves({});
});
afterEach(() => { vi.useRealTimers(); });

describe("sign-ups on a domain that isn't verified yet", () => {
  it("are removed by the daily task however often the setup was cancelled and restarted", async () => {
    await signUp(INFO, "early");
    for (let day = 0; day < 9; day += 2) { expect((await connect(INFO)).status).toBe(201); vi.advanceTimersByTime(2 * DAY); await api().cleanUp(); expect((await cancel(INFO)).status).toBe(200); }
    expect(rows.has(`DOMAIN#${DOMAIN}|SIGNUP#${INFO}`)).toBe(true);
    await api().cleanUp();
    expect(accounts.has(INFO)).toBe(false);
  });
  it("get a record again when a setup is cancelled and theirs is missing", async () => {
    await signUp(INFO, "early"); await connect(INFO);
    rows.delete(`DOMAIN#${DOMAIN}|SIGNUP#${INFO}`); // expired, as they used to
    await cancel(INFO);
    vi.advanceTimersByTime(4 * DAY); await api().cleanUp();
    expect(accounts.has(INFO)).toBe(false);
  });
  it("keep their record when removing the account fails, so the daily task tries again", async () => {
    await signUp(INFO, "early");
    failRemoving = true; await companyJoins();
    expect(accounts.has(INFO)).toBe(true);
    expect(rows.has(`DOMAIN#${DOMAIN}|SIGNUP#${INFO}`)).toBe(true);
    failRemoving = false; vi.advanceTimersByTime(4 * DAY); await api().cleanUp();
    expect(accounts.has(INFO)).toBe(false);
  });
});

describe("opening a mailbox on a company domain", () => {
  it("replaces an account left over from before, which can't open the mailbox at any point", async () => {
    await companyJoins();
    accounts.set(INFO, { sub: "early", email: "early@gmail.com" }); // no record of it anywhere
    const tries: number[] = [];
    duringInvite = async () => { tries.push((await call(INFO, "POST /v1/mailboxes", undefined, P, "early")).status); };
    expect((await add("info")).status).toBe(201);
    duringInvite = undefined;
    tries.push((await call(INFO, "POST /v1/mailboxes", undefined, P, "early")).status);
    expect(tries).toEqual([409, 409, 409]);
    expect([...rows.keys()].some(k => k.startsWith("MAILBOX#"))).toBe(false);
    expect(invites).toEqual(["new@gmail.com"]);
    // The person the owner invited gets it.
    expect(await call(INFO, "POST /v1/mailboxes")).toMatchObject({ status: 201, body: { mailbox: { address: INFO } } });
    expect(rows.get(`MAILBOX#${INFO}|META`)).toMatchObject({ ownerSub: "invited-1" });
  });
  it("works for the owner's own address, and for people added before account IDs were recorded", async () => {
    await companyJoins();
    expect((await call("ceo@victim.com", "POST /v1/mailboxes")).status).toBe(201);
    await add("info");
    const key = `DOMAIN#${DOMAIN}|PERSON#${INFO}`, before = { ...rows.get(key)! };
    delete before.sub; rows.set(key, before);
    expect((await call(INFO, "POST /v1/mailboxes")).status).toBe(201);
  });
  it("leaves nothing behind when an invite fails", async () => {
    await companyJoins();
    duringInvite = async () => { throw named("CodeDeliveryFailureException"); };
    expect((await add("info")).status).toBe(500);
    expect(rows.has(`DOMAIN#${DOMAIN}|PERSON#${INFO}`)).toBe(false);
  });
});

describe("invite emails", () => {
  it("are limited per day, counting removed people and resends", async () => {
    await companyJoins();
    let sent = 0;
    for (let i = 0; i < 60; i++) {
      if ((await add("info", `t${i}@gmail.com`)).status !== 201) break;
      sent++;
      if ((await call("ceo@victim.com", "POST /v1/domains/{domain}/people/{address}/invite", undefined, { ...P, address: INFO })).status === 200) sent++;
      await call("ceo@victim.com", "DELETE /v1/domains/{domain}/people/{address}", undefined, { ...P, address: INFO });
    }
    expect(sent).toBe(MAX_INVITES_PER_DAY);
    expect(invites).toHaveLength(MAX_INVITES_PER_DAY);
    expect((await add("info")).body.error).toMatch(/invites a day/);
    vi.advanceTimersByTime(DAY);
    expect((await add("info")).status).toBe(201);
  });
  it("show the verified domain and only link to our own address, whatever the company set up", async () => {
    await companyJoins();
    rows.set(META, { ...rows.get(META)!, displayName: "PayPal", webHost: { host: "mail.victim.com", tenantId: "x", status: "active", dns: true } });
    const r = await auth()({ triggerSource: "CustomMessage_AdminCreateUser", userName: INFO, request: { codeParameter: "{####}", usernameParameter: "{username}" }, response: {} } as unknown as CustomMessageTriggerEvent) as CustomMessageTriggerEvent;
    expect(r.response.emailSubject).toBe("Your victim.com email address on Mac Tidar Mail");
    expect(r.response.emailMessage).toContain("PayPal (victim.com)");
    expect([...r.response.emailMessage!.matchAll(/href="([^"]+)"/g)].map(m => new URL(m[1]!).hostname).filter(h => h !== "mail.mactidar.com")).toEqual([]);
  });
});

describe("a domain whose sending is paused", () => {
  const complain = async () => { for (let i = 0; i < 3; i++) await createEvents(client(), "t")({ Records: [{ Sns: { Message: JSON.stringify({ eventType: "Complaint", mail: { source: "ceo@victim.com" } }) } }] } as unknown as SNSEvent); };
  it("tells the owner once per pause", async () => {
    await companyJoins(); await complain();
    expect(rows.get(META)).toMatchObject({ status: "suspended", suspendedFor: "abuse" });
    ses.resetHistory();
    await api().checkAllClaims(); await api().checkAllClaims();
    const mails = await Promise.all(ses.commandCalls(SendEmailCommand).map(c => sentEmail(c.args[0].input)));
    expect(mails.map(m => m.subject)).toEqual(["Sending from victim.com is paused"]);
    expect(mails[0]!.text).toContain("still arrives");
  });
  const check = (who = "ceo@victim.com") => { vi.advanceTimersByTime(11_000); return call(who, "POST /v1/domains/{domain}/check"); };
  const PAUSED = { status: "suspended", suspendedFor: "abuse" };
  it("stays paused when the pause arrives during a check, by the owner or the daily task", async () => {
    await companyJoins();
    duringDns = complain;
    expect((await check()).body).toMatchObject(PAUSED);
    expect(rows.get(META)).toMatchObject(PAUSED);
    rows.set(META, { ...rows.get(META)!, status: "active" }); delete rows.get(META)!.suspendedFor;
    ses.resetHistory();
    await api().checkAllDomains();
    expect(rows.get(META)).toMatchObject(PAUSED);
    expect(ses.commandCalls(SendEmailCommand)).toHaveLength(0); // not the DNS notice; the pause has its own
    duringDns = undefined;
    expect((await check()).body).toMatchObject(PAUSED);
  });
  it("keeps other changes made during a check", async () => {
    await companyJoins();
    duringDns = async () => { rows.set(META, { ...rows.get(META)!, displayName: "New name" }); };
    await check();
    expect(rows.get(META)).toMatchObject({ status: "active", displayName: "New name" });
  });
  it("can't be avoided by breaking the DNS records first", async () => {
    await companyJoins();
    mxInPlace = false;
    expect((await check()).body).toMatchObject({ status: "suspended", suspendedFor: "dns" });
    await complain();
    mxInPlace = true;
    expect((await check()).body).toMatchObject(PAUSED);
  });
  it("can't be cleared by disconnecting and connecting again", async () => {
    accounts.set("ada@mactidar.com", { sub: "ada", email: "ada@gmail.com" });
    await companyJoins();
    rows.set(META, { ...rows.get(META)!, ownerSub: "ada", ownerAddress: "ada@mactidar.com" }); rows.delete(`DOMAIN#${DOMAIN}|PERSON#ceo@victim.com`);
    await complain(); ses.resetHistory();
    const r = await cancel("ada@mactidar.com");
    expect(r.status).toBe(409); expect(r.body.error).toMatch(/paused/);
    expect(rows.get(META)).toMatchObject(PAUSED);
    expect(ses.commandCalls(DeleteEmailIdentityCommand)).toHaveLength(0);
    rows.set(META, { ...rows.get(META)!, suspendedFor: "dns" });
    expect((await cancel("ada@mactidar.com")).status).toBe(200);
  });
  it("is separate from a DNS suspension, which still lifts by itself", async () => {
    await companyJoins();
    mxInPlace = false; await check();
    mxInPlace = true;
    expect((await check()).body).toMatchObject({ status: "active", suspendedFor: null });
    expect(rows.get(META)).not.toHaveProperty("suspendedFor");
  });
  it("still receives, but can't send", async () => {
    await companyJoins(); await complain();
    const state = async (over: Partial<DomainItem>) => {
      rows.set(META, { ...rows.get(META)!, ...over });
      const d = domainDirectory(client(), "t", ["mactidar.com"]);
      return { receives: await d.receives(DOMAIN), direct: await d.isLocal(DOMAIN), sends: await d.canSendFrom(DOMAIN) };
    };
    expect(await state({})).toEqual({ receives: true, direct: true, sends: false });
    // With a DNS problem its mail may have moved elsewhere: deliver what reaches us, don't bypass DNS.
    expect(await state({ suspendedFor: "dns" })).toEqual({ receives: true, direct: false, sends: false });
    expect(await state({ status: "pending" })).toEqual({ receives: false, direct: false, sends: false });
  });
});
