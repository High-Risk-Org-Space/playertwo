// Used by worker-deploy.yml, in the Cloudflare account the Actions token belongs to.
// 1. Make sure a workers.dev subdomain exists (random, like the old one) so `wrangler deploy` can publish.
// 2. Fill an empty database_id in wrangler.toml: reuse a D1 database named playertwo-telemetry, or create it.
// The token is only read from the environment and never printed. Ids are not secrets.
import { readFileSync, writeFileSync, appendFileSync } from "node:fs";
import { randomBytes } from "node:crypto";

const token = process.env.CLOUDFLARE_API_TOKEN;
const account = process.env.CLOUDFLARE_ACCOUNT_ID;
const dbName = "playertwo-telemetry";
const tomlPath = new URL("./wrangler.toml", import.meta.url);

if (!token || !account) { console.error("CLOUDFLARE_API_TOKEN and CLOUDFLARE_ACCOUNT_ID must be set"); process.exit(1); }
if (!/^[0-9a-fA-F]{32}$/.test(account)) { console.error("CLOUDFLARE_ACCOUNT_ID is not a 32-character hex account id"); process.exit(1); }

async function api(path, method = "GET", payload) {
  const res = await fetch("https://api.cloudflare.com/client/v4" + path, {
    method,
    headers: { Authorization: "Bearer " + token, "Content-Type": "application/json" },
    body: payload ? JSON.stringify(payload) : undefined,
  });
  let body;
  try { body = await res.json(); } catch { body = { success: false, errors: [{ message: "non-JSON response" }] }; }
  return { status: res.status, body };
}
const why = (label, r) => `${label}: HTTP ${r.status} ${(r.body.errors || []).map((e) => e.message).join("; ")}`;
const fail = (...lines) => { console.error(lines.join("\n")); process.exit(1); };

// 1. workers.dev subdomain
let sub = await api(`/accounts/${account}/workers/subdomain`);
let subdomain = sub.body?.result?.subdomain;
if (!subdomain) {
  // Only create one when Cloudflare clearly says there is none (404 / code 10007); any other failure aborts.
  const none = sub.status === 404 || (sub.body.errors || []).some((e) => e.code === 10007);
  if (!none) fail("Could not read the workers.dev subdomain; not creating one.", why("GET subdomain", sub));
  const letters = "abcdefghijklmnopqrstuvwxyz";
  const name = Array.from(randomBytes(10), (b) => letters[b % 26]).join("");
  const made = await api(`/accounts/${account}/workers/subdomain`, "PUT", { subdomain: name });
  subdomain = made.body?.result?.subdomain;
  if (!subdomain) fail("No workers.dev subdomain, and creating one failed.", why("GET subdomain", sub), why("PUT subdomain", made));
  console.log("Created workers.dev subdomain " + subdomain);
} else console.log("workers.dev subdomain: " + subdomain);
const workerName = readFileSync(tomlPath, "utf8").match(/^name\s*=\s*"([^"]+)"/m)?.[1];
if (process.env.GITHUB_OUTPUT && workerName) appendFileSync(process.env.GITHUB_OUTPUT, `url=https://${workerName}.${subdomain}.workers.dev\n`);

// 2. D1 id
const toml = readFileSync(tomlPath, "utf8");
const current = toml.match(/database_id\s*=\s*"([^"]*)"/);
if (current && current[1]) { console.log("wrangler.toml already has database_id=" + current[1]); process.exit(0); }

const list = await api(`/accounts/${account}/d1/database?name=${encodeURIComponent(dbName)}&per_page=100`);
if (list.status !== 200) fail("Could not list D1 databases (does the token have Account / D1 / Edit?).", why("GET d1/database", list));
let id = (list.body.result || []).find((r) => r.name === dbName)?.uuid;
let created = false;
if (!id) {
  const made = await api(`/accounts/${account}/d1/database`, "POST", { name: dbName });
  id = made.body?.result?.uuid;
  if (!id) fail("Creating the D1 database failed.", why("POST d1/database", made));
  created = true;
}
if (!/^[0-9a-fA-F-]{36}$/.test(id)) fail("Unexpected D1 id format: " + id);
writeFileSync(tomlPath, toml.replace(/database_id = ""/, `database_id = "${id}"`));
console.log(`${created ? "Created" : "Found"} D1 ${dbName} database_id=${id}`);
if (process.env.GITHUB_STEP_SUMMARY) appendFileSync(process.env.GITHUB_STEP_SUMMARY, `D1 \`${dbName}\` ${created ? "created" : "found"}: \`${id}\` (commit this into wrangler.toml)\n`);
