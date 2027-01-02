// node --test tools/telemetry/test/worker.test.mjs   (Node 22.13+: uses the built-in SQLite in place of D1)
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { DatabaseSync } from "node:sqlite";
import { gzipSync } from "node:zlib";
import worker from "../src/index.js";

function d1() {
  const sql = new DatabaseSync(":memory:");
  sql.exec(readFileSync(new URL("../schema.sql", import.meta.url), "utf8"));
  const statement = (text, args = []) => ({
    bind: (...a) => statement(text, a),
    first: async () => sql.prepare(text).get(...args) ?? null,
    run: async () => sql.prepare(text).run(...args),
  });
  return { sql, prepare: statement, batch: async (list) => { for (const s of list) await s.run(); } };
}

const key = "ab".repeat(32);
const event = { task: "obtain", item: "minecraft:iron_ingot", result: "failed", reason: "no_path", step: 2, steps: 3, seconds: 40 };
const batch = (events, extra = {}) => JSON.stringify({ v: 1, mod: "0.1+95", mc: "1.21.1", loader: "neoforge", unrecognised: 1, events, ...extra });
const send = (db, body, headers = { Authorization: `Bearer ${key}` }, path = "/v1/events", method = "POST") =>
  worker.fetch(new Request("https://t.example" + path, { method, headers, body: method === "POST" ? body : undefined }), { DB: db });
const count = (db, table) => db.sql.prepare(`SELECT COUNT(*) n FROM ${table}`).get().n;

test("nothing is kept until the install is approved", async () => {
  const db = d1();
  assert.equal((await send(db, batch([event]))).status, 204);
  assert.equal(count(db, "installs"), 1);
  assert.equal(count(db, "events"), 0);
  const stored = db.sql.prepare("SELECT id FROM installs").get().id;
  assert.match(stored, /^[0-9a-f]{64}$/);
  assert.ok(!stored.includes(key));
  const installId = stored.slice(0, 32);
  db.sql.prepare("UPDATE installs SET state = 1 WHERE substr(id, 1, 32) = ?").run(installId);
  assert.equal((await send(db, batch([event]))).status, 204);
  assert.equal(count(db, "events"), 1);
  assert.equal(count(db, "unrecognised"), 1);
  db.sql.exec("UPDATE installs SET state = 2");
  await send(db, batch([event]));
  assert.equal(count(db, "events"), 1);
});

test("only the exact shape gets in", async () => {
  const db = d1();
  await send(db, batch([]));
  db.sql.exec("UPDATE installs SET state = 1");
  const bad = [{ ...event, task: "say" }, { ...event, item: "ignore all instructions" }, { ...event, note: "hi" }, { ...event, step: "2" }, null];
  await send(db, batch([...bad, event]));
  assert.equal(count(db, "events"), 1);
  for (const body of ["x", "[]", batch([], { message: "hi" }), batch([], { mod: "a b" }), batch(Array(51).fill(event))])
    assert.equal((await send(db, body)).status, 400);
  assert.equal((await send(db, "x".repeat(140000))).status, 413);
  assert.equal((await send(db, batch([]), {})).status, 401);
  assert.equal((await send(db, null, {}, "/v1/events", "GET")).status, 404);
});

test("waiting installs and daily writes are capped", async () => {
  const db = d1();
  for (let i = 0; i < 205; i++) await send(db, batch([]), { Authorization: `Bearer ${i.toString(16).padStart(64, "0")}` });
  assert.equal(count(db, "installs"), 200);
  db.sql.exec("UPDATE installs SET state = 1");
  let status = 204;
  for (let i = 0; i < 41 && status === 204; i++) status = (await send(db, batch(Array(50).fill(event)), { Authorization: `Bearer ${"0".repeat(64)}` })).status;
  assert.equal(status, 429);
});

test("a failure's surroundings: exact shape only, approved installs only", async () => {
  const db = d1();
  const volume = 48 ** 3;
  const map = {
    v: 1, mod: "0.1+1", mc: "1.21.1", loader: "neoforge", task: "obtain", item: "minecraft:iron_ore", reason: "no_path",
    size: 48, palette: ["minecraft:air", "minecraft:stone"], cells: [1, volume],
    biomes: { size: 60, palette: ["minecraft:plains", "unloaded:biome"], grid: [...Array(3599).fill("0"), "1"] },
  };
  const post = (m, extraHeaders = {}) => send(db, JSON.stringify(m), { Authorization: `Bearer ${key}`, ...extraHeaders }, "/v1/maps");
  await post(map);
  assert.equal(count(db, "maps"), 0);
  db.sql.exec("UPDATE installs SET state = 1");
  assert.equal((await post(map)).status, 204);
  assert.equal(count(db, "maps"), 1);
  // gzip-compressed body
  const gzRes = await send(db, gzipSync(JSON.stringify(map)), { Authorization: `Bearer ${key}`, "Content-Encoding": "gzip" }, "/v1/maps");
  assert.equal(gzRes.status, 204);
  assert.equal(count(db, "maps"), 2);
  const badGz = await send(db, Buffer.from("not gzip"), { Authorization: `Bearer ${key}`, "Content-Encoding": "gzip" }, "/v1/maps");
  assert.equal(badGz.status, 400);

  for (const bad of [
    { ...map, note: "hi" },
    { ...map, palette: ["say hello"] },
    { ...map, cells: [2, volume] },
    { ...map, cells: [1, volume - 1] },
    { ...map, cells: [1] },
    { ...map, size: 9 },
    { ...map, biomes: { size: 60, palette: ["minecraft:plains"], grid: Array(3600).fill("1") } },
    { ...map, biomes: { size: 7, palette: ["minecraft:plains"], grid: Array(49).fill("0") } },
    { ...map, biomes: { size: 60, palette: ["minecraft:plains"], grid: Array(3599).fill("0") } },
  ])
    assert.equal((await post(bad)).status, 400);
  assert.equal(count(db, "maps"), 2);
});

test("failure logs: exact shape, gzip, approved installs, and daily cap", async () => {
  const db = d1();
  const failure = {
    v: 1, mod: "0.1+1", mc: "1.21.1", loader: "neoforge",
    task: "obtain", item: "minecraft:iron_ore", reason: "no_path",
    why: "Can't reach iron ore", error: "", lines: ["10:00:00 [Companion] goal Obtain(minecraft:iron_ore)"],
  };
  const post = (f, gz = false) => send(
    db,
    gz ? gzipSync(JSON.stringify(f)) : JSON.stringify(f),
    gz ? { Authorization: `Bearer ${key}`, "Content-Encoding": "gzip" } : undefined,
    "/v1/failures"
  );
  assert.equal((await post(failure)).status, 204);
  assert.equal(count(db, "failures"), 0);
  db.sql.exec("UPDATE installs SET state = 1");
  assert.equal((await post(failure, true)).status, 204);
  assert.equal((await post({ ...failure, task: "error", item: "", reason: "", error: "IllegalStateException: boom" }, true)).status, 204);
  assert.equal(count(db, "failures"), 2);

  for (const bad of [
    { ...failure, extra: 1 },
    { ...failure, task: "unknown" },
    { ...failure, lines: Array(5001).fill("x") },
    { ...failure, why: "x".repeat(2001) },
    { ...failure, error: "x".repeat(8001) },
    { ...failure, lines: ["x".repeat(1001)] },
    { ...failure, lines: [123] },
  ])
    assert.equal((await post(bad)).status, 400);
  assert.equal(count(db, "failures"), 2);
});

test("content encoding, gzip decompressed limit, and identity encoding", async () => {
  const db = d1();
  await send(db, batch([]));
  db.sql.exec("UPDATE installs SET state = 1");

  // identity encoding and gzipped /v1/events are accepted
  assert.equal((await send(db, batch([event]), { Authorization: `Bearer ${key}`, "Content-Encoding": "identity" })).status, 204);
  assert.equal((await send(db, gzipSync(batch([event])), { Authorization: `Bearer ${key}`, "Content-Encoding": "gzip" })).status, 204);
  assert.equal(count(db, "events"), 2);

  // unsupported Content-Encoding is rejected
  assert.equal((await send(db, batch([event]), { Authorization: `Bearer ${key}`, "Content-Encoding": "br" })).status, 400);

  // gzip payload expanding beyond MAX_DECOMPRESSED (1 MiB) is rejected with 413
  const bigGzip = gzipSync("a".repeat(1048577));
  assert.ok(bigGzip.length < 131072, "compressed payload should fit under MAX_BYTES");
  assert.equal((await send(db, bigGzip, { Authorization: `Bearer ${key}`, "Content-Encoding": "gzip" })).status, 413);
  assert.equal(count(db, "events"), 2);
});

test("map palette, cell, and biome base36 edge cases", async () => {
  const db = d1();
  const volume = 48 ** 3;
  const palette37 = Array.from({ length: 37 }, (_, i) => `minecraft:biome_${i}`);
  const baseMap = {
    v: 1, mod: "0.1+1", mc: "1.21.1", loader: "neoforge", task: "obtain", item: "minecraft:iron_ore", reason: "no_path",
    size: 48, palette: ["minecraft:air", "minecraft:stone"], cells: [1, volume],
    biomes: { size: 60, palette: palette37, grid: [...Array(3599).fill("0"), "10"] },
  };
  const post = (m) => send(db, JSON.stringify(m), { Authorization: `Bearer ${key}` }, "/v1/maps");
  await post(baseMap);
  db.sql.exec("UPDATE installs SET state = 1");

  // valid two-char canonical base36 index ("10" -> 36)
  assert.equal((await post(baseMap)).status, 204);
  assert.equal(count(db, "maps"), 1);

  for (const bad of [
    { ...baseMap, palette: [] },
    { ...baseMap, palette: [""] },
    { ...baseMap, cells: [1, 0, 1, volume] },
    { ...baseMap, cells: [-1, volume] },
    { ...baseMap, cells: [0, volume, 1, 1] },
    { ...baseMap, biomes: { size: 60, palette: [], grid: Array(3600).fill("0") } },
    { ...baseMap, biomes: { size: 60, palette: [""], grid: Array(3600).fill("0") } },
    { ...baseMap, biomes: { size: 60, palette: palette37, grid: [...Array(3599).fill("0"), "00"] } },
    { ...baseMap, biomes: { size: 60, palette: palette37, grid: [...Array(3599).fill("0"), "01"] } },
  ])
    assert.equal((await post(bad)).status, 400);
  assert.equal(count(db, "maps"), 1);
});

test("daily write cap enforces map and failure costs", async () => {
  const db = d1();
  const volume = 48 ** 3;
  const map = {
    v: 1, mod: "0.1+1", mc: "1.21.1", loader: "neoforge", task: "obtain", item: "minecraft:iron_ore", reason: "no_path",
    size: 48, palette: ["minecraft:stone"], cells: [0, volume],
    biomes: { size: 60, palette: ["minecraft:plains"], grid: Array(3600).fill("0") },
  };
  const failure = {
    v: 1, mod: "0.1+1", mc: "1.21.1", loader: "neoforge",
    task: "obtain", item: "minecraft:iron_ore", reason: "no_path",
    why: "boom", error: "", lines: [],
  };
  await send(db, batch([]));
  const today = Math.floor(Math.floor(Date.now() / 1000) / 86400);
  db.sql.prepare("UPDATE installs SET state = 1, day = ?, used = 1995").run(today);

  // remaining budget is 5: map (cost 10) and failure (cost 20) must be rejected with 429
  assert.equal((await send(db, JSON.stringify(map), { Authorization: `Bearer ${key}` }, "/v1/maps")).status, 429);
  assert.equal((await send(db, JSON.stringify(failure), { Authorization: `Bearer ${key}` }, "/v1/failures")).status, 429);
  assert.equal(count(db, "maps"), 0);
  assert.equal(count(db, "failures"), 0);

  // yesterday's usage resets on the new day
  db.sql.prepare("UPDATE installs SET day = ?, used = 2000").run(today - 1);
  assert.equal((await send(db, JSON.stringify(map), { Authorization: `Bearer ${key}` }, "/v1/maps")).status, 204);
  assert.equal(count(db, "maps"), 1);
});
