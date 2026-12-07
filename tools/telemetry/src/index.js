// Write-only receiver for Player Two telemetry. There is no way to read anything back through it.
const MAX_BYTES = 131072, MAX_DECOMPRESSED = 1048576, BATCH = 50, SIDE = 48, PALETTE = 256, BIOME_SIDE = 60, BIOME_PALETTE = 1296, MAX_LOG_LINES = 5000;
const MAP_COST = 10, FAILURE_COST = 20, PER_DAY = 2000, MAX_WAITING = 200, WAIT_DAYS = 7;
const TASKS = ["obtain", "deliver", "goto", "flatten", "refuel", "smeltery", "unload", "job", "farm"];
const RESULTS = ["done", "failed", "cancelled"];
const REASONS = ["", "no_route", "no_tool", "no_fuel", "no_container", "no_path", "no_station", "missing_item", "stuck", "other"];
const LOADERS = ["fabric", "forge", "neoforge", "other"];
const ITEM = /^([a-z0-9_.-]{1,32}:[a-z0-9_./-]{1,64})?$/;
const VERSION = /^[A-Za-z0-9.+_-]{1,32}$/;
const BASE36 = /^[0-9a-z]{1,2}$/;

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
  if (!exactly(m, ["v", "mod", "mc", "loader", "task", "item", "reason", "size", "palette", "cells", "biomes"]) || m.v !== 1 || m.size !== SIDE) return null;
  if (!matches(VERSION, m.mod) || !matches(VERSION, m.mc) || !oneOf(LOADERS, m.loader)) return null;
  if (!oneOf(TASKS, m.task) || !matches(ITEM, m.item) || !oneOf(REASONS, m.reason)) return null;
  if (!Array.isArray(m.palette) || m.palette.length < 1 || m.palette.length > PALETTE || !m.palette.every((id) => id !== "" && matches(ITEM, id))) return null;
  const volume = SIDE ** 3;
  if (!Array.isArray(m.cells) || m.cells.length < 2 || m.cells.length % 2 !== 0 || m.cells.length > volume * 2) return null;
  let total = 0;
  for (let i = 0; i < m.cells.length; i += 2) {
    const idx = m.cells[i], count = m.cells[i + 1];
    if (!whole(idx, m.palette.length - 1) || !Number.isInteger(count) || count < 1 || count > volume) return null;
    total += count;
    if (total > volume) return null;
  }
  if (total !== volume) return null;
  const b = m.biomes;
  if (!exactly(b, ["size", "palette", "grid"]) || b.size !== BIOME_SIDE) return null;
  if (!Array.isArray(b.palette) || b.palette.length < 1 || b.palette.length > BIOME_PALETTE || !b.palette.every((id) => id !== "" && matches(ITEM, id))) return null;
  if (!Array.isArray(b.grid) || b.grid.length !== BIOME_SIDE ** 2) return null;
  for (const code of b.grid) {
    if (!matches(BASE36, code)) return null;
    const idx = Number.parseInt(code, 36);
    if (idx.toString(36) !== code || idx >= b.palette.length) return null;
  }
  return m;
}

export function parseFailure(text) {
  let f;
  try { f = JSON.parse(text); } catch { return null; }
  if (!exactly(f, ["v", "mod", "mc", "loader", "task", "item", "reason", "why", "error", "lines"]) || f.v !== 1) return null;
  if (!matches(VERSION, f.mod) || !matches(VERSION, f.mc) || !oneOf(LOADERS, f.loader)) return null;
  if ((!oneOf(TASKS, f.task) && f.task !== "error") || !matches(ITEM, f.item) || !oneOf(REASONS, f.reason)) return null;
  if (typeof f.why !== "string" || f.why.length > 2000) return null;
  if (typeof f.error !== "string" || f.error.length > 8000) return null;
  if (!Array.isArray(f.lines) || f.lines.length > MAX_LOG_LINES || !f.lines.every((l) => typeof l === "string" && l.length <= 1000)) return null;
  return f;
}

async function readLimited(stream, limit) {
  const chunks = [];
  let size = 0;
  for await (const chunk of stream) {
    size += chunk.length;
    if (size > limit) return null;
    chunks.push(chunk);
  }
  return new Uint8Array(await new Blob(chunks).arrayBuffer());
}

async function body(request) {
  if (!request.body) return { text: "" };
  const raw = await readLimited(request.body, MAX_BYTES);
  if (raw === null) return { status: 413 };
  const enc = (request.headers.get("Content-Encoding") ?? "").toLowerCase();
  if (enc === "gzip") {
    try {
      const stream = new Response(raw).body.pipeThrough(new DecompressionStream("gzip"));
      const out = await readLimited(stream, MAX_DECOMPRESSED);
      if (out === null) return { status: 413 };
      return { text: new TextDecoder().decode(out) };
    } catch {
      return { status: 400 };
    }
  }
  if (enc !== "" && enc !== "identity") return { status: 400 };
  return { text: new TextDecoder().decode(raw) };
}

const sha256 = async (s) => [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)))].map((b) => b.toString(16).padStart(2, "0")).join("");

const answer = (status) => new Response(null, { status });

export default {
  async fetch(request, env) {
    const path = new URL(request.url).pathname;
    if (request.method !== "POST" || (path !== "/v1/events" && path !== "/v1/maps" && path !== "/v1/failures")) return answer(404);
    const key = /^Bearer ([0-9a-f]{64})$/.exec(request.headers.get("Authorization") ?? "")?.[1];
    if (!key) return answer(401);
    const read = await body(request);
    if (read.status) return answer(read.status);
    const isMap = path === "/v1/maps", isFailure = path === "/v1/failures";
    const batch = isMap ? parseMap(read.text) : isFailure ? parseFailure(read.text) : parse(read.text);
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

    const cost = isMap ? MAP_COST : isFailure ? FAILURE_COST : batch.events.length + 1;
    const used = (install.day === day ? install.used : 0) + cost;
    if (used > PER_DAY) return answer(429);
    const writes = [db.prepare("UPDATE installs SET seen = ?, day = ?, used = ? WHERE id = ?").bind(now, day, used, id)];
    if (isMap) {
      writes.push(db.prepare("INSERT INTO maps VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
        .bind(id, now, batch.mod, batch.mc, batch.loader, batch.task, batch.item, batch.reason, JSON.stringify(batch.palette), JSON.stringify(batch.cells), JSON.stringify(batch.biomes)));
    } else if (isFailure) {
      writes.push(db.prepare("INSERT INTO failures VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
        .bind(id, now, batch.mod, batch.mc, batch.loader, batch.task, batch.item, batch.reason, batch.why, batch.error, JSON.stringify(batch.lines)));
    }
    for (const e of batch.events ?? []) {
      writes.push(db.prepare("INSERT INTO events VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
        .bind(id, now, batch.mod, batch.mc, batch.loader, e.task, e.item, e.result, e.reason, e.step, e.steps, e.seconds));
    }
    if (!isMap && !isFailure && batch.unrecognised) writes.push(db.prepare("INSERT INTO unrecognised VALUES (?, ?, ?, ?)").bind(id, now, batch.mod, batch.unrecognised));
    await db.batch(writes);
    return answer(204);
  },
};
