# Player Two

An AI companion that plays alongside you ("player 2"), in single- and multiplayer, with data-driven support for modded resources and mechanics.

> NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.

## What it does
- A real mob (`playertwo:companion`) with its own 45-slot inventory, saved with the world.
- **No waiting on growth**: crops and the like only count when a ripe one is already in sight.
- **Planner**: backward-chains through every recipe the game has loaded (vanilla and modded), world drops (blocks, mobs, bucket/fluid interactions), tool tiers, stations (furnace, cutting board, cooking pot...) and fuel. It uses what it already carries first, preferring whichever alternative it has most of.
- **Idle chores**: with nothing to do it punches trees and keeps a stock of logs. `farm` harvests ripe crops and replants them.
- **Queues and reasons**: several orders ("get 16 oak log then deliver them", "also..."), kept across fights, death and restarts; when stuck it says why.
- **Survival and growth**: it eats, equips gear, fights or flees, feeds its owner, places torches and puts out fires; health, damage, defence, speed, carry space and work speed grow with use, with abilities per skill. Death leaves a grave; revival costs materials.
- **Mob farming**: asking for a mob drop (ender pearl, blaze rod, ghast tear...) farms it in a loop — kill, recover the drop, eat if hurt, wait at the anchor for the next one. Endermen are fought in melee under a two-block ceiling (never shot; they teleport away from projectiles), blazes at snowball/bow range strafing fireballs and breaking line of sight from a spawner crowd, ghasts from the side at bow range so the tear falls somewhere reachable.
- **Jobs and work orders**: farming, trees, animals, fishing, brewing, hauling, sorting, guarding and more over a marked area, with item filters, priorities, redstone pause, home area and work/sleep schedule.
- **Storage**: remembers what containers hold, uses marked ones first, fetches and delivers requests, keeps stock rules; AE2 and Refined Storage networks through an interface or grid (Forge 1.20.1). With JEI, press G over an item to ask for it.
- **Telemetry** (on by default, `/companion telemetry on|off`): how asked-for tasks end (task type, item id, done/failed/cancelled, a fixed failure word, step, seconds), a count of requests it did not understand, and mod, game and loader versions. For a failure, also the block ids in a 48×48×48 cube around the companion, the chunk biomes in a 60×60 grid around it, the task's debug-log lines and a caught-error summary — scrubbed of player and companion names, marked place names and coordinates before sending. If the game crashes in playertwo code, a minimal crash report (exception class, playertwo stack frames, task type; no message, no log lines) is saved and sent on the next launch. No names, world coordinates or typed text. Only installs whose ID has been approved are kept (`tools/telemetry`). Sent to a write-only Cloudflare Worker, which does not store IP addresses.
- **Reports**: `/companion report <what went wrong>` zips the companions' state, the mod's recent log and the mod list (player names, addresses, file paths and tokens taken out), saves it in `config/playertwo/reports` and shows links to upload it, to open a prefilled issue and to open the folder. Nothing is sent by the mod unless `config/playertwo/report.properties` has a `token=` (it then uploads to the private repository itself).
- **Chat**: `p2 get 3 cobblestone` (Player Two), `p3 farm`, `everyone follow`, `companion stay` (the nearest), `p3 where` (also draws a line of sparks to it and outlines it for a few seconds), `p2 why` (what it is trying to do, which step it is on and what for)... Unknown phrasing goes to an optional LLM (settings below); the model only picks a goal, the local planner does the work.
- **Right-click the companion** for its backpack (45 slots) with action tabs along the top: follow (which also defends you), stay, farm, get, unload, flatten, preferences, settings. The title shows what it's doing. **Shift+right-click** the companion and then open a container to have it unload into that container. Companions are named Player Two, Player 3, Player 4… and each gets one of 16 generated skins.
- **Auto-loot**: what it mines or kills goes straight into its inventory in the same tick, so no item entities are spawned, tracked or synced. It runs after the break/kill has finished, so loot modifiers and other mods' drop logic are already applied; anything it can't hold or isn't allowed to take is left as a normal drop.
- **Unload**: the menu's Unload button (or "unload" in chat) walks to the container you're looking at, or the nearest one, and stores everything except tools, armour and one stack of its scaffolding block.
- **Climbing and finishing jobs**: it pillars up, or bridges out across a gap, with scaffolding blocks to reach targets (fetching about half as many again as it expects to need, or turning spare logs into planks, and taking them down after), cuts through leaves in the way instead of reaching through them, and finishes the whole tree before moving on.
- **Trees**: the whole connected tree is found when the first log is targeted and cut from the bottom up, log by log; it is never left half done unless the rest can't be reached. Instant felling (Settings, off by default) drops it all at once, taking as long as the logs would one by one. FallingTree, Tree Harvester and HT's TreeChop are used when installed.
- **Polymorph**: when one input could make several things, the furnace or machine is told which recipe was planned (the cheapest way to what was asked for).
- **Vein mining**: with VeinMiner installed, one break takes the vein and the companion collects what it drops; without it the vein is mined out block by block.
- **Tidy work**: whole trees and whole ore veins are taken; dirt, sand and stone come out as one cut two blocks high, kept away from water.
- **Flatten**: the menu's Flatten button, then shift+right-click a block: everything higher than it in the square around is removed (containers and machines are left). "p2 flatten" uses the level you stand on.
- **Building**: "p2 build a shelter" puts up a 5×5 hut (walls two high, flat roof, doorway) where it stands, gathering the timber itself — or cobblestone, then dirt, if no wood can be got. "p2 build a nether portal" lays the minimal 10-obsidian frame (corners omitted); lighting it is still yours to do. Layouts are data (`core/blueprint/Blueprints.java`): a build is a list of blocks at offsets, materials gathered through the planner like any other order, cells already standing not gathered for. See `docs/building.md`.
- **Teleport** (toggle in Settings): like a pet, it jumps to you when left behind or stuck, and gets itself out of water it can't swim out of.
- **Plays fair**: it only targets blocks it could see. With nothing in sight it stairs down to the ore's usual depth and branch mines (1x2 tunnels, side branches every third block).
- **Exploration**: "find the stronghold" throws eyes of ender and triangulates from their flight (never a server structure lookup), "find a fortress" sweeps east-west in the nether watching for nether brick in loaded chunks, and "explore east 512" walks a long leg, holding the chunks ahead loaded as it goes. See `docs/exploration.md` for the design and its limits.
- **Debug**: Debug tracing is on by default for now (`/companion debug off` to stop); it writes a trace (goals, plans, steps, stuck events) to `logs/playertwo-debug.log`; `debug trace` and `debug snapshot` show the latest in chat. While it is in danger (short of air, in lava, hurt, stuck) it also records, every second, its air, health, motion, how far up the surface is and a map of the blocks around it. A watchdog aborts a job after 5 s without movement, loot or digging progress.
- **Preferences** (blacklist/whitelist, preferred materials, preferred/disabled recipes): the menu's Preferences page (add from a grid of every item or by clicking one in your inventory; click an entry to remove it; in Preferred, left click moves it up) or `/companion menu`; `/companion pref ...` does the same by command. Saved to `config/playertwo/preferences.json`.
- **Smeltery** (Tinkers' Construct): to cast something it feeds solid metal into the smeltery behind a faucet (alloy parts in their ratio), waits and pours. `p2 check the smeltery` says what it holds; `p2 empty the smeltery` casts the contents back into blocks, ingots and nuggets with the casts it carries; `p2 refuel` also carries fuel from other tanks into its fuel tanks with a bucket or any fluid container.
- **Glyphs** (Ars Nouveau): pick the glyph on the Scribe's Table, which costs your experience, then ask for it.
- **Experience and enchanting**: it earns vanilla experience levels of its own (kills, ore mining, emptying a furnace, fishing, breeding; orbs it walks through count too, and mending gear drinks them first) and spends them like a player. `p2 enchant diamond sword` (or `enchant diamond pickaxe with fortune`) uses an enchanting table it can see or one it carries, choosing between the table's offers by cost and the enchantment each shows; `repair diamond sword` / `combine diamond swords` do anvil work with repair material or a spare copy, and `disenchant diamond sword` strips a stack at a grindstone and takes the experience back. It needs the lapis, levels and station a player would; death costs it a share of its levels.

## Mod support
Recipes, tags and loot tables are read from the running game, so most mods work with no help. A mod's custom recipe types need an *adapter pack*: a JSON file at `data/<namespace>/playertwo_adapters/<mod>.json` (datapacks and modpacks can ship or override these). `/companion debug` lists recipe types that have no adapter yet. Bundled: vanilla, Farmer's Delight, Create, Botania, Tech Reborn, Mekanism, Thermal, AE2, Immersive Engineering, Powah, Ender IO, Industrial Foregoing (generators only), Mystical Agriculture, Ars Nouveau and Blood Magic. Recipes that need fluids are not done.

## Keeping the jar up to date
`python tools/playertwo_update.py "<instance folder>"` swaps the jar in that instance whenever a new signed `dev` build is released, picking the build from the instance's loader and game version (CurseForge, Modrinth app or an installed jar). It verifies the checksum and the signature against a key pinned in the script before installing (see TESTING.md). The folder is remembered. Add `--autostart` once to also run it at Windows login.

## Custom looks and sounds
A resource pack can replace any skin (`assets/playertwo/textures/entity/companion_0.png` to `companion_15.png`, standard player skin layout) and any sound (`assets/playertwo/sounds.json`). Pick one with `p2 skin 3`.

## Settings (`config/playertwo/settings.json`)
- `autonomy`: `ALWAYS` (default), `OWNER_ONLY`, `COMMANDED_ONLY` (never starts chores; set this on servers that restrict automation).
- `auto_loot` (default `true`): the deposit-on-break behaviour above.
- `llm`: `json_mode` (default `true`; asks OpenAI-compatible servers for JSON-only output), `protocol` (`openai` for Ollama/LM Studio/vLLM, or `anthropic`), `endpoint`, `model`, `api_key_env` (the key is read from that environment variable and never written to disk). Disabled while `endpoint` is empty.

## Local language model
A small model ships inside the jar (`playertwo/intent.bin.gz`, about 200 KB, pure Java, no server): when the chat rules don't recognise a line it works out which job is meant and picks out the item and amount. Retrain it with `tools/microllm/TrainBundled.java`; turn it off with `"bundled_model": false`. It is an intent classifier, not a conversational model. For a larger one:

`tools/microllm/` generates training data from your pack's item list, tunes a 0.3-0.5 B model to map chat to goals, and scores it. See its README; no trained model ships yet.

## Building
NeoForge on a machine with about 4 GiB available: the NeoForm decompile step launches Vineflower with a fixed 4 GiB heap and gets killed. Cap every JVM below that with `_JAVA_OPTIONS=-Xmx3g` (the JVM applies it after the command line, so it wins) and the build completes (~6 min, `-PlowMem` not needed). 2g is too little (Vineflower reports out of memory).
`./gradlew :fabric-1.21.1:build :fabric-1.20.1:build` (JDK 25 runs Gradle; toolchains 21 and 17 compile).
- NeoForge 1.21.1: `./gradlew -PlowMem :neoforge-1.21.1:build` compiles without decompiling Minecraft (needs a previous NeoForm run's deobfuscated jar in the Gradle cache or `-PmojmapJar=`); the default path uses ModDevGradle and needs about 4 GB of heap for its decompile step.
- Forge 1.20.1: written, not built in CI-free dev containers; enable with `-PwithForge`.
- 26.x: Gradle wiring only; enable with `-Pwith26` (about 77 source-level API breaks remain).
- Dev runs with real mods: `-PtestMods-1.21.1=farmers-delight-refabricated:1.21.1-3.3.6` (resolved from Modrinth's maven; never shipped).

Layers: `core` (pure Java, no Minecraft) + `mc-common` (version-agnostic game code) + `compat-<mc>` (one class per Minecraft version) + `platform-<loader>`.

