// Write-only receiver for Player Two telemetry. There is no way to read anything back through it.
const MAX_BYTES = 16384, BATCH = 50, SIDE = 9, PALETTE = 64, MAP_COST = 10, PER_DAY = 2000, MAX_WAITING = 200, WAIT_DAYS = 7;
const TASKS = ["obtain", "deliver", "goto", "flatten", "refuel", "smeltery", "unload", "job", "farm"];
const RESULTS = ["done", "failed", "cancelled"];
const REASONS = ["", "no_route", "no_tool", "no_fuel", "no_container", "no_path", "no_station", "missing_item", "stuck", "other"];
const LOADERS = ["fabric", "forge", "neoforge", "other"];
const ITEM = /^([a-z0-9_.-]{1,32}:[a-z0-9_./-]{1,64})?$/;
const VERSION = /^[A-Za-z0-9.+_-]{1,32}$/;

const whole = (n, max) => Number.isInteger(n) && n >= 0 && n <= max;
const oneOf = (list, v) => typeof v === "string" && list.includes(v);
const matches = (re, v) => typeof v === "string" && re.test(v);
const exactly = (o, keys) => o !== null && typeof o === "object" && !Array.isArray(o) && Object.keys(o).length === keys.length && keys.every((k) => Object.hasOwn(o, k));

const validEvent = (e) => exactly(e, ["task", "item", "result", "reason", "step", "steps", "seconds"])
  && oneOf(TASKS, e.task) && matches(ITEM, e.item) && oneOf(RESULTS, e.result) && oneOf(REASONS, e.reason)
  && whole(e.step, 999) && whole(e.steps, 999) && whole(e.seconds, 86400);

export function parse(text) {
  let b;
  try { b = JSON.parse(text); } catch { return null; }
  if (!exactly(b, ["v", "mod", "mc", "loader", "unrecognised", "events"]) || b.v !== 1) return null;
  if (!matches(VERSION, b.mod) || !matches(VERSION, b.mc) || !oneOf(LOADERS, b.loader)) return null;
  if (!whole(b.unrecognised, 10000) || !Array.isArray(b.events) || b.events.length > BATCH) return null;
  return { ...b, events: b.events.filter(validEvent) };
}

export function parseMap(text) {
  let m;
  try { m = JSON.parse(text); } catch { return null; }
  if (!exactly(m, ["v", "mod", "mc", "loader", "task", "item", "reason", "size", "palette", "cells"]) || m.v !== 1 || m.size !== SIDE) return null;
  if (!matches(VERSION, m.mod) || !matches(VERSION, m.mc) || !oneOf(LOADERS, m.loader)) return null;
  if (!oneOf(TASKS, m.task) || !matches(ITEM, m.item) || !oneOf(REASONS, m.reason)) return null;
  if (!Array.isArray(m.palette) || m.palette.length < 1 || m.palette.length > PALETTE || !m.palette.every((id) => id !== "" && matches(ITEM, id))) return null;
  if (!Array.isArray(m.cells) || m.cells.length !== SIDE ** 3 || !m.cells.every((c) => whole(c, m.palette.length - 1))) return null;
  return m;
}

async function body(request) {
  if (!request.body) return "";
  const chunks = [];
  let size = 0;
  for await (const chunk of request.body) {
    size += chunk.length;
    if (size > MAX_BYTES) return null;
    chunks.push(chunk);
  }
  return new TextDecoder().decode(await new Blob(chunks).arrayBuffer());
}

const sha256 = async (s) => [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)))].map((b) => b.toString(16).padStart(2, "0")).join("");

const answer = (status) => new Response(null, { status });

export default {
  async fetch(request, env) {
    const path = new URL(request.url).pathname;
    if (request.method !== "POST" || (path !== "/v1/events" && path !== "/v1/maps")) return answer(404);
    const key = /^Bearer ([0-9a-f]{64})$/.exec(request.headers.get("Authorization") ?? "")?.[1];
    if (!key) return answer(401);
    const text = await body(request);
    if (text === null) return answer(413);
    const isMap = path === "/v1/maps";
    const batch = isMap ? parseMap(text) : parse(text);
    if (!batch) return answer(400);

    const db = env.DB, id = await sha256(key), now = Math.floor(Date.now() / 1000), day = Math.floor(now / 86400);
    const install = await db.prepare("SELECT state, day, used FROM installs WHERE id = ?").bind(id).first();
    // Unknown, waiting and blocked installs all get the same answer, and nothing they send is kept.
    if (!install) {
      await db.prepare("DELETE FROM installs WHERE state = 0 AND seen < ?").bind(now - WAIT_DAYS * 86400).run();
      await db.prepare("INSERT OR IGNORE INTO installs (id, seen) SELECT ?, ? WHERE (SELECT COUNT(*) FROM installs WHERE state = 0) < ?").bind(id, now, MAX_WAITING).run();
      return answer(204);
    }
    if (install.state !== 1) return answer(204);

    const used = (install.day === day ? install.used : 0) + (isMap ? MAP_COST : batch.events.length + 1);
    if (used > PER_DAY) return answer(429);
    const writes = [db.prepare("UPDATE installs SET seen = ?, day = ?, used = ? WHERE id = ?").bind(now, day, used, id)];
    if (isMap) {
      writes.push(db.prepare("INSERT INTO maps VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
        .bind(id, now, batch.mod, batch.mc, batch.loader, batch.task, batch.item, batch.reason, JSON.stringify(batch.palette), JSON.stringify(batch.cells)));
    }
    for (const e of batch.events ?? []) {
      writes.push(db.prepare("INSERT INTO events VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
        .bind(id, now, batch.mod, batch.mc, batch.loader, e.task, e.item, e.result, e.reason, e.step, e.steps, e.seconds));
    }
    if (!isMap && batch.unrecognised) writes.push(db.prepare("INSERT INTO unrecognised VALUES (?, ?, ?, ?)").bind(id, now, batch.mod, batch.unrecognised));
    await db.batch(writes);
    return answer(204);
  },
};
