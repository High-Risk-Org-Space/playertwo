# Manual Testing

Checks that still need a real Minecraft client rather than headless scenarios.

## Reports
- Run `/companion report <message>` in a real client and verify the report links, `[Open folder]` button, and auto-upload to the private repo when `config/playertwo/report.properties` has a `token=` (since telemetry only sends task outcomes and 9×9×9 block maps, not `debug.log` or `game.log`).

## Telemetry
- Approve a test install's 32-hex `installId` in the Cloudflare D1 database (`tools/telemetry/README.md`), run a real game session, finish and fail a few tasks, and confirm events and failure maps arrive in D1.
- Verify the one-time in-game telemetry notice appears, clicking the install ID copies it to the clipboard, and `/companion telemetry off` stops sending.

## Vein mining & Polymorph
- Verify VeinMiner and Polymorph integration outside NeoForge 1.21.1 (Fabric 1.20.1, Fabric 1.21.1, Forge 1.20.1).
- Test FTB Ultimine and other vein-mining mods against ore veins and multi-block targets.

## Tinkers' Construct smeltery
- Building a smeltery from scratch, making/fetching casts, and running smeltery tasks on Fabric and NeoForge builds.
- Temporary station pickup after smeltery and casting work finishes.
