// What the phone apps need from the server: changes since a time, the device list, deleting an
// account and the minimum version.
import { DynamoDBClient } from "@aws-sdk/client-dynamodb";
import { DeleteCommand, DynamoDBDocumentClient, GetCommand, PutCommand, QueryCommand, UpdateCommand } from "@aws-sdk/lib-dynamodb";
import { ListObjectVersionsCommand, S3Client } from "@aws-sdk/client-s3";
import { SESv2Client } from "@aws-sdk/client-sesv2";
import { mockClient } from "aws-sdk-client-mock";
import type { APIGatewayProxyEventV2WithJWTAuthorizer } from "aws-lambda";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { createHandler } from "../../src/api/handler";

const ddb = mockClient(DynamoDBDocumentClient), s3 = mockClient(S3Client);
const users = { invite: vi.fn(), resendInvite: vi.fn(), remove: vi.fn() };
const ADDRESS = "sam@mactidar.com", PK = `MAILBOX#${ADDRESS}`;
const seconds = () => Math.floor(Date.now() / 1000);
const api = () => createHandler({ ddb: DynamoDBDocumentClient.from(new DynamoDBClient({})), s3: new S3Client({}), ses: new SESv2Client({}), account: async () => null, users,
  config: { table: "t", bucket: "b", configurationSet: "c", localDomains: ["mactidar.com"], region: "af-south-1", signupDomain: "mactidar.com", minAppVersion: "1.2" } });
const call = async (routeKey: string, o: { claims?: Record<string, unknown> | null; body?: unknown; q?: Record<string, string>; ua?: string } = {}) => {
  const r = await api()({ routeKey, pathParameters: { address: ADDRESS }, queryStringParameters: o.q, body: o.body === undefined ? undefined : JSON.stringify(o.body), isBase64Encoded: false,
    requestContext: { http: { userAgent: o.ua ?? "" }, ...(o.claims === null ? {} : { authorizer: { jwt: { claims: { sub: "sub-a", username: ADDRESS, auth_time: seconds() - 5, ...o.claims }, scopes: [] } } }) } } as unknown as APIGatewayProxyEventV2WithJWTAuthorizer);
  return { status: r.statusCode!, body: JSON.parse(r.body as string) };
};
const META = { pk: PK, sk: "META", address: ADDRESS, ownerSub: "sub-a", status: "active" };
const message = (id: string) => ({ pk: PK, sk: `MSG#2026-12-01T00:00:00.000Z#${id}`, type: "message", id, folder: "inbox", attachmentKeys: ["att/secret"], bodyKey: "msg/secret", keyFingerprint: "f", header: "h", toAddresses: [], ccAddresses: [], labels: [] });

beforeEach(() => { ddb.reset(); s3.reset(); Object.values(users).forEach(f => f.mockReset()); ddb.on(GetCommand).resolves({ Item: META }); });

describe("changes since a time", () => {
  const route = "GET /v1/mailboxes/{address}/messages/changes";
  const since = () => new Date(Date.now() - 3600_000).toISOString();

  it("returns changed messages and deletions, without storage keys, and a slightly earlier next time", async () => {
    ddb.on(QueryCommand).resolves({ Items: [message("a"), { pk: PK, sk: "DELETED#MSG#x#b", type: "deleted", msgSk: "MSG#x#b" }] });
    const s = since(), r = await call(route, { q: { since: s } });
    expect(r.status).toBe(200);
    expect(r.body.messages.map((m: { id: string }) => m.id)).toEqual(["a"]);
    expect(JSON.stringify(r.body)).not.toContain("secret");
    expect(r.body).toMatchObject({ deleted: ["MSG#x#b"], more: false });
    expect(Date.parse(r.body.next)).toBeLessThanOrEqual(Date.now() - 59_000);
    expect(ddb.commandCalls(QueryCommand)[0]!.args[0].input).toMatchObject({ IndexName: "gsi3", ExpressionAttributeValues: { ":c": `${PK}#CHANGES`, ":s": s } });
  });
  it("continues exactly where a full page stopped", async () => {
    const at = new Date().toISOString() + "#a";
    ddb.on(QueryCommand).resolves({ Items: [message("a")], LastEvaluatedKey: { pk: PK, sk: "x", gsi3pk: "x", gsi3sk: at } });
    expect((await call(route, { q: { since: since() } })).body).toMatchObject({ next: at, more: true });
    expect((await call(route, { q: { since: at } })).status).toBe(200);
  });
  it("refuses anything that isn't a time, a time too long ago, and someone else's mailbox", async () => {
    expect((await call(route, {})).status).toBe(400);
    expect((await call(route, { q: { since: "2026" } })).status).toBe(400);
    expect((await call(route, { q: { since: "2020-01-01T00:00:00Z" } })).status).toBe(404);
    expect((await call(route, { q: { since: since() }, claims: { sub: "sub-b" } })).status).toBe(404);
    expect(ddb.commandCalls(QueryCommand)).toHaveLength(0);
  });
  it("drops an item another mailbox's key ended up on", async () => {
    ddb.on(QueryCommand).resolves({ Items: [{ ...message("a"), pk: "MAILBOX#other@mactidar.com" }] });
    expect((await call(route, { q: { since: since() } })).body.messages).toEqual([]);
  });
  it("records a change when a message is updated, and leaves a marker when one is deleted", async () => {
    const sk = message("a").sk;
    ddb.on(UpdateCommand).resolves({}); ddb.on(PutCommand).resolves({}); ddb.on(DeleteCommand).resolves({});
    expect((await call("PATCH /v1/mailboxes/{address}/messages", { body: { sks: [sk], set: { read: true } } })).body).toEqual({ updated: 1 });
    const u = ddb.commandCalls(UpdateCommand)[0]!.args[0].input;
    expect(u.UpdateExpression).toContain("gsi3sk = :cs");
    expect(u.ExpressionAttributeValues![":cs"]).toMatch(/^20\d\d-.*Z#a$/);
    ddb.on(GetCommand, { Key: { pk: PK, sk } }).resolves({ Item: { ...message("a"), folder: "trash" } });
    s3.on(ListObjectVersionsCommand).resolves({});
    expect((await call("POST /v1/mailboxes/{address}/messages/delete", { body: { sks: [sk] } })).body).toEqual({ deleted: 1 });
    const marker = ddb.commandCalls(PutCommand)[0]!.args[0].input.Item!;
    expect(marker).toMatchObject({ pk: PK, sk: `DELETED#${sk}`, type: "deleted", msgSk: sk, gsi3pk: `${PK}#CHANGES` });
    expect(marker.expiresAt).toBeGreaterThan(seconds() + 89 * 86400);
    expect(JSON.stringify(marker)).not.toContain("header");
  });
});

describe("your devices", () => {
  it("names a device from the app, or from the browser", async () => {
    ddb.on(QueryCommand).resolves({ Count: 0 }); ddb.on(PutCommand).resolves({});
    await call("POST /v1/sessions", { body: { persistent: true, name: "Mac Tidar Mail\u0000 on <b>iPhone" } });
    await call("POST /v1/sessions", { body: { persistent: true }, ua: "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 Chrome/140.0 Safari/537.36" });
    expect(ddb.commandCalls(PutCommand).map(c => c.args[0].input.Item!.name)).toEqual(["Mac Tidar Mail on b iPhone", "Chrome on Mac"]);
  });
  it("lists live sessions newest first, without their keys", async () => {
    const s = (id: string, usedAgo: number, left = 1000) => ({ pk: `SESSION#${id}`, gsi1sk: id, ownerSub: "sub-a", clientKey: "SECRET", name: id, ttlSeconds: left + usedAgo, createdAt: "c", expiresAt: seconds() + left });
    ddb.on(QueryCommand).resolves({ Items: [s("old", 900), s("new", 10), s("gone", 10, -5), { ...s("theirs", 1), ownerSub: "sub-b" }] });
    const r = await call("GET /v1/sessions");
    expect(r.body.sessions.map((x: { id: string }) => x.id)).toEqual(["new", "old"]);
    expect(JSON.stringify(r.body)).not.toContain("SECRET");
  });
});

describe("deleting an account", () => {
  const del = (o: Parameters<typeof call>[1] = {}) => call("DELETE /v1/account", { body: { address: ADDRESS }, ...o });
  beforeEach(() => { ddb.on(PutCommand).resolves({}); ddb.on(UpdateCommand).resolves({}); ddb.on(DeleteCommand).resolves({}); ddb.on(QueryCommand).resolves({ Items: [] }); });

  it("closes the mailbox, queues its mail for deletion, ends sessions, retires the address and removes the sign-in", async () => {
    ddb.on(QueryCommand, { ExpressionAttributeValues: { ":o": "SESSIONS#sub-a" } }).resolves({ Items: [{ pk: "SESSION#1" }] });
    expect(await del()).toEqual({ status: 200, body: { deleted: true } });
    const puts = ddb.commandCalls(PutCommand).map(c => c.args[0].input.Item!);
    expect(puts.find(i => i.sk === "RESERVATION")).toMatchObject({ pk: `RESERVED#${ADDRESS}`, backupEmail: "", retired: true });
    expect(puts.find(i => i.sk === "RESERVATION")).not.toHaveProperty("expiresAt"); // never handed out again
    expect(puts.find(i => i.sk === "PURGE")).toMatchObject({ address: ADDRESS, ownerSub: "sub-a", gsi2pk: "PURGES" });
    expect(ddb.commandCalls(UpdateCommand)[0]!.args[0].input.ExpressionAttributeValues).toEqual({ ":d": "deleted" });
    expect(ddb.commandCalls(DeleteCommand)[0]!.args[0].input.Key).toEqual({ pk: "SESSION#1", sk: "KEY" });
    expect(users.remove).toHaveBeenCalledWith(ADDRESS);
  });
  it("needs a recent sign-in and the right address", async () => {
    expect((await del({ claims: { auth_time: seconds() - 3600 } })).status).toBe(403);
    expect((await del({ claims: { auth_time: undefined } })).status).toBe(403);
    expect((await del({ body: { address: "someone@mactidar.com" } })).status).toBe(400);
    expect((await del({ body: {} })).status).toBe(400);
    expect(ddb.commandCalls(PutCommand)).toHaveLength(0);
    expect(users.remove).not.toHaveBeenCalled();
  });
  it("leaves company addresses to the company, and a company's owner to remove the domain first", async () => {
    expect((await del({ claims: { username: "sam@yourcompany.example" }, body: { address: "sam@yourcompany.example" } })).status).toBe(409);
    ddb.on(QueryCommand).resolves({ Items: [{ domain: "yourcompany.example" }] });
    expect((await del()).status).toBe(409);
    expect(users.remove).not.toHaveBeenCalled();
  });
  it("can be repeated if it stopped halfway, but never touches someone else's mailbox", async () => {
    ddb.on(GetCommand).resolves({ Item: { ...META, status: "deleted" } });
    expect((await del()).status).toBe(200);
    ddb.on(GetCommand).resolves({ Item: { ...META, ownerSub: "sub-b" } });
    expect((await del()).status).toBe(404);
  });
});

it("tells anyone the oldest app version allowed, without a sign-in", async () => {
  expect(await call("GET /v1/app", { claims: null })).toEqual({ status: 200, body: { minimum: "1.2" } });
});
