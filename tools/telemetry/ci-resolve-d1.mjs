// Fill wrangler.toml database_id when empty. Used by worker-deploy.yml.
// Looks at the live worker's D1 binding first, then the account's D1 list
// by name. Never creates a database. Prints the id; does not print the token.
import { readFileSync, writeFileSync } from "node:fs";

const token = process.env.CLOUDFLARE_API_TOKEN;
const account = process.env.CLOUDFLARE_ACCOUNT_ID;
const worker = "xkbgbgqdth";
const expectedName = "playertwo-telemetry";
const tomlPath = new URL("./wrangler.toml", import.meta.url);

if (!token || !account) {
  console.error("CLOUDFLARE_API_TOKEN and CLOUDFLARE_ACCOUNT_ID must be set");
  process.exit(1);
}
if (!/^[0-9a-fA-F]{32}$/.test(account)) {
  console.error("CLOUDFLARE_ACCOUNT_ID is not a 32-character hex account id");
  process.exit(1);
}

const toml = readFileSync(tomlPath, "utf8");
const current = toml.match(/database_id\s*=\s*"([^"]*)"/);
if (current && current[1] && current[1].length > 0) {
  console.log("wrangler.toml already has database_id=" + current[1]);
  process.exit(0);
}

async function api(path) {
  const res = await fetch("https://api.cloudflare.com/client/v4" + path, {
    headers: { Authorization: "Bearer " + token, "Content-Type": "application/json" },
  });
  let body;
  try {
    body = await res.json();
  } catch {
    body = { success: false, errors: [{ message: "non-JSON response, HTTP " + res.status }] };
  }
  return { status: res.status, body };
}

const errors = (label, status, body) => {
  const msgs = (body && body.errors) ? body.errors.map((e) => e.message || JSON.stringify(e)).join("; ") : "";
  return `${label}: HTTP ${status}${msgs ? " — " + msgs : ""}`;
};

const settings = await api(`/accounts/${account}/workers/scripts/${worker}/settings`);
const listed = await api(`/accounts/${account}/d1/database?name=${encodeURIComponent(expectedName)}&per_page=100`);
const all = await api(`/accounts/${account}/d1/database?per_page=100`);

const bindings = settings.body?.result?.bindings || settings.body?.result?.script?.bindings || [];
const bound = bindings.find((b) => (b.type === "d1" || b.type === "d1_database") && (b.name === "DB" || b.binding === "DB" || !b.name));
const boundId = bound && (bound.id || bound.database_id || bound.uuid);

const rowsOf = (body) => {
  if (!body) return [];
  if (Array.isArray(body.result)) return body.result;
  if (Array.isArray(body)) return body;
  return body.result?.databases || body.databases || [];
};
const named = [...rowsOf(listed.body), ...rowsOf(all.body)].find((r) => r && r.name === expectedName);
const namedId = named && (named.uuid || named.id);

const id = boundId || namedId;
if (id && /^[0-9a-fA-F-]{36}$/.test(id)) {
  writeFileSync(tomlPath, toml.replace(/database_id = ""/, `database_id = "${id}"`));
  const how = boundId ? "from the live worker's DB binding" : "from the account D1 list";
  console.log(`Resolved ${expectedName} database_id=${id} (${how})`);
  process.exit(0);
}

const notes = [];
notes.push(errors(`GET workers/scripts/${worker}/settings`, settings.status, settings.body));
if (settings.status === 200) {
  const types = bindings.map((b) => `${b.type}:${b.name || b.binding || "?"}`).join(", ") || "(none)";
  notes.push(`worker ${worker} bindings: ${types}`);
}
notes.push(errors("GET d1/database (by name)", listed.status, listed.body));
notes.push(errors("GET d1/database (list)", all.status, all.body));
if (all.status === 200) {
  const rows = rowsOf(all.body);
  notes.push(`D1 databases visible to this token: ${rows.length}${rows.length ? " (" + rows.map((r) => r.name).join(", ") + ")" : ""}`);
}
if (settings.status === 401 || listed.status === 401 || all.status === 401) {
  notes.push("The API token was rejected. Check CLOUDFLARE_API_TOKEN.");
} else if (settings.status === 404 && (listed.status === 404 || listed.status === 400)) {
  notes.push("The account id may be wrong, or this token cannot see the worker.");
} else if (all.status === 200 && rowsOf(all.body).length === 0 && settings.status === 200 && !boundId) {
  notes.push("The worker is visible but has no D1 binding, and no D1 database named playertwo-telemetry exists in this account. Create it (or widen the token to Account / D1 / Edit) and re-run.");
} else if (all.status === 200 && rowsOf(all.body).length === 0) {
  notes.push("This token can see no D1 databases. It may be missing Account / D1 / Edit, or the database was created in a different account.");
}
console.error("Could not resolve the playertwo-telemetry D1 id.\n" + notes.join("\n"));
process.exit(1);
