# Xray

Client-side Minecraft mod that renders configured ore and inventory blocks through terrain.
Everything runs on the client — no server-side logic, no networking; works on any server the
client can join (subject to that server's rules).

## Performance & hardware constraints

Designed for a bounded, predictable budget on both CPU and GPU:

- **Scan cost is capped per tick** (131,072 block checks) via a resumable per-chunk scan
  task; whole 16³ sections are skipped with a cheap palette pre-check
  (`section.maybeHas`), so air/stone-only sections cost almost nothing. Scan load scales
  with the configured distance, **not** with mod count.
- **No per-block allocation** on hot paths: positions and chunk keys are packed `long`s in
  `fastutil` collections.
- **Chunk results are cached** and refreshed on a staggered schedule (each chunk once per
  100 ticks, phase-offset by chunk key so the per-tick load stays flat). Only chunks the
  server actually sent are scanned. Results within 8 blocks of the player are re-validated
  every tick so mined blocks vanish from the overlay immediately.
- **GPU footprint** is one static vertex buffer plus a small dynamic outline buffer;
  geometry memory scales with visible matches inside the configured distance (8–256
  blocks). Lowering `distance` is the main lever on weak hardware — it bounds scanning,
  memory, and overdraw simultaneously.
- **Rebuilds are rate-limited** (max 4/s), so bursts of scan results (e.g. after toggling)
  can't cause per-frame geometry churn.
- Catalog probing of modded block entities is fully defensive (`Throwable`-safe), so broken
  or level-dependent modded code (e.g. Sophisticated Backpacks) can't crash startup —
  failed probes just mean "not an inventory" until observed live in the world.

## Keybinds (rebindable, category "Xray")

- **X** — toggle xray on/off
- **P** — open the config screen in-game

## Configuration

Config file: `config/xray-client.toml` (client type). The in-game screen (P key, or the
mod-list config button) edits everything and saves on Done.

- `enabled` — master switch (also toggled by X).
- `distance` — highlight radius in blocks, 8–256.
- `targets` — selectors to render. Two forms:
    - `"minecraft:diamond_ore"` — block id
    - `"#forge:ores"` — block tag (`#` prefix)
- `blacklist` — selectors excluded even when matched by targets; **the blacklist always
  wins**. Three forms:
    - `"minecraft:coal_ore"` — block id
    - `"#forge:ores"` — block tag (`#` prefix)
    - `"@create"` — every block registered by that mod (`@` prefix)

In the config screen: click a row (or its ADD button) to toggle it as a target, click the
row's BAN button to toggle it on the blacklist, and use the blacklist text field +
Ban/Unban button for free-form entries such as `@modid`. The "Blacklisted" filter tab lists
blacklisted rows; `@modid` entries show in the footer count and are removed by entering the
same text again.

## Building from source

### This branch: `forge-1.20.1`

| Requirement | Version                                   |
|-------------|-------------------------------------------|
| JDK         | 17                                        |
| Loader      | Forge 47.4.20 (accepts `[47,)`)           |
| Minecraft   | 1.20.1 (accepts `[1.20.1,1.21)`)          |
| Build tool  | Gradle wrapper (included) + ForgeGradle 6 |
| Mappings    | `official` (Mojang)                       |

```
git clone <repo> && git checkout forge-1.20.1
gradlew build            # Windows (use ./gradlew on Linux/macOS)
```

Output: `build/libs/xray-1.0.0-mc1.20.1.jar` (reobfuscated, ready to drop into `mods/`).

Other useful tasks:

```
gradlew runClient                        # launch a development client
gradlew genIntellijRuns / genEclipseRuns # generate IDE run configs
gradlew --refresh-dependencies           # fix a corrupt dependency cache
```

Notes:

- The **first** invocation decompiles Minecraft — expect several minutes and ~3 GB heap
  (`org.gradle.jvmargs=-Xmx3G` is preset). The Gradle daemon is disabled, so every
  invocation pays JVM startup.
- All mod metadata (mod version, MC/Forge version ranges, description) lives in
  `gradle.properties` and is expanded into `mods.toml` / `pack.mcmeta` at build time —
  edit `gradle.properties`, not the resource files.

### Future branches

Planned per-loader toolchains (build instructions will live on each branch's own README):

| Branch target   | Build tool   | JDK |
|-----------------|--------------|-----|
| NeoForge 1.20.x | NeoGradle    | 17  |
| NeoForge 1.21.x | ModDevGradle | 21  |
| Fabric 1.20.x   | fabric-loom  | 17  |
| Fabric 1.21.x   | fabric-loom  | 21  |

Porting surface is deliberately small: the mixin (`LevelRendererMixin`), the render-stage
hook (Forge's `RenderLevelStageEvent` → loader equivalent), the capability probe in
`TargetCatalog` (Forge item handler → loader item API), and the config backend
(`ForgeConfigSpec` → loader config library). Scanner, renderer geometry, catalog
classification, and the config screen are loader-agnostic.

## License

All Rights Reserved (see `gradle.properties`).
