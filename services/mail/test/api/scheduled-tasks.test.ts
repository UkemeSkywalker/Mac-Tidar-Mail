// The scheduled tasks when some domains' nameservers never answer: everyone else still gets checked,
// and a run always ends by itself.
import { DynamoDBClient } from "@aws-sdk/client-dynamodb";
import { DynamoDBDocumentClient, QueryCommand, UpdateCommand } from "@aws-sdk/lib-dynamodb";
import { S3Client } from "@aws-sdk/client-s3";
import { GetEmailIdentityCommand, SESv2Client } from "@aws-sdk/client-sesv2";
import { mockClient } from "aws-sdk-client-mock";
import { beforeEach, describe, expect, it } from "vitest";
import { createHandler } from "../../src/api/handler";
import { DnsUnavailable } from "../../src/shared/dns";
import { NO_CLAIM_CHECKS, type Resolver } from "../../src/shared/domains";

const ddb = mockClient(DynamoDBDocumentClient), ses = mockClient(SESv2Client);
const SLOW_MS = 60; // stands in for the DNS time limit
let domains: Record<string, unknown>[], claims: Record<string, unknown>[], looked: string[];

const item = (domain: string, over = {}) => ({ pk: `DOMAIN#${domain}`, domain, ownerSub: "o", ownerAddress: "ada@mactidar.com", displayName: "X", dkimTokens: ["a", "b", "c"], checks: NO_CLAIM_CHECKS, createdAt: new Date().toISOString(), ...over });
const domain = (name: string, over = {}) => item(name, { sk: "META", type: "domain", status: "active", ...over });
const claim = (name: string, over = {}) => item(name, { sk: "CLAIM#o", type: "claim", token: "t", ...over });
const slow = (n: number) => Array.from({ length: n }, (_, i) => `0${i}-slow.com`);

const dns: Resolver = {
  resolveMx: async n => {
    looked.push(n);
    if (n.includes("slow")) { await new Promise(r => setTimeout(r, SLOW_MS)); throw new DnsUnavailable(n); }
    return [{ exchange: "inbound-smtp.af-south-1.amazonaws.com", priority: 10 }];
  },
  resolveTxt: async () => [],
};
const api = () => createHandler({ ddb: DynamoDBDocumentClient.from(new DynamoDBClient({})), s3: new S3Client({}), ses: new SESv2Client({}), dns, account: async () => null,
  config: { table: "t", bucket: "b", configurationSet: "c", localDomains: ["mactidar.com"], region: "af-south-1", signupDomain: "mactidar.com" } });

beforeEach(() => {
  ddb.reset(); ses.reset(); looked = []; domains = []; claims = [];
  ses.on(GetEmailIdentityCommand).resolves({ DkimAttributes: { Status: "SUCCESS" } });
  ddb.on(QueryCommand).callsFake(i => { const p = i.ExpressionAttributeValues[":p"]; return { Items: p === "DOMAINS" ? domains : p === "CLAIMS" ? claims : [] }; });
  // Keeps the two timestamps the order depends on.
  ddb.on(UpdateCommand).callsFake(i => {
    const row = [...domains, ...claims].find(x => x.pk === i.Key.pk && x.sk === i.Key.sk), v = i.ExpressionAttributeValues;
    if (row && v[":at"]) row.checkedAt = v[":at"]; else if (row && v[":t"]) row.triedAt = v[":t"];
    return {};
  });
});

describe.each([["domains", "checkAllDomains"], ["claims", "checkAllClaims"]] as const)("checking %s", (kind, task) => {
  const fill = (names: string[]) => { if (kind === "domains") domains = names.map(n => domain(n)); else claims = names.map(n => claim(n)); };
  it("carries on with the others while slow ones wait", async () => {
    fill([...slow(4), ...Array.from({ length: 30 }, (_, i) => `ok${i}.com`)]);
    expect(await api()[task](Date.now() + SLOW_MS * 50)).toMatchObject({ checked: 30, failed: 4, skipped: 0 });
  });
  it("ends by itself when time runs out, and checks the ones it missed first next time", async () => {
    fill([...slow(40), "zebra.com"]);
    const started = Date.now(), first = await api()[task](started + SLOW_MS * 2);
    expect(Date.now() - started).toBeLessThan(SLOW_MS * 6);
    expect(first.skipped).toBeGreaterThan(0);
    // However many slow ones there are, everyone is reached: nobody is tried twice before all are tried once.
    for (let run = 0; run < 20 && !looked.includes("zebra.com"); run++) await api()[task](Date.now() + SLOW_MS * 2);
    expect(looked).toContain("zebra.com");
    const before = looked.slice(0, looked.indexOf("zebra.com"));
    expect(new Set(before).size).toBe(before.length);
    // From then on it goes ahead of everything that didn't answer.
    await new Promise(r => setTimeout(r, 5));
    if (kind === "domains") { looked = []; await api()[task](Date.now() + SLOW_MS); expect(looked[0]).toBe("zebra.com"); }
  });
});

it("cleaning up never looks at DNS", async () => {
  domains = slow(10).map(n => domain(n));
  expect(await api().cleanUp()).toEqual({ abandoned: 0, purged: 0, failed: 0, skipped: 0 });
  expect(looked).toEqual([]);
});
