// Cancelled logins. Removing a device from "Your devices" has to end its Cognito login too, but
// only the device itself holds the refresh token Cognito needs to revoke it. Every access token
// carries the id of the login it came from (`origin_jti`), so we note the cancelled ones and
// refuse them wherever an access token is accepted.
import { GetCommand, PutCommand, type DynamoDBDocumentClient } from "@aws-sdk/lib-dynamodb";

/** Longer than any refresh token lasts (90 days on phones), so a login can't outlive its note. */
const KEEP_S = 91 * 86400;
const key = (login: string) => ({ pk: `LOGIN#${login}`, sk: "ENDED" });

/** The login an access token came from. */
export const loginOf = (claims: Record<string, unknown> | undefined): string | undefined => {
  const id = claims?.origin_jti;
  return typeof id === "string" && /^[A-Za-z0-9_-]{1,64}$/.test(id) ? id : undefined;
};

export async function endLogin(ddb: DynamoDBDocumentClient, table: string, login: string) {
  await ddb.send(new PutCommand({ TableName: table, Item: { ...key(login), expiresAt: Math.floor(Date.now() / 1000) + KEEP_S } }));
}

export async function loginEnded(ddb: DynamoDBDocumentClient, table: string, login: string): Promise<boolean> {
  return !!(await ddb.send(new GetCommand({ TableName: table, Key: key(login), ConsistentRead: true }))).Item;
}
