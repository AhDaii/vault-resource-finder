# Vault Resource Finder

[![CI](https://github.com/AhDaii/vault-resource-finder/actions/workflows/ci.yml/badge.svg)](https://github.com/AhDaii/vault-resource-finder/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/AhDaii/vault-resource-finder)](https://github.com/AhDaii/vault-resource-finder/releases)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

**English** | [简体中文](README.zh-CN.md)

A **client-side** Minecraft **1.18.2 / Forge 40.3.11** mod for **Vault Hunters 3** that tells you at a glance which Vault themes and rooms contain any block, ore, or loot item — complete with interactive 2D `.nbt` room minimaps, vanilla-style JEI integration, and real-time in-Vault item tracking.

> **Dynamic by design:** Vault Resource Finder parses your local `config/the_vault/gen/` registries, template pools, palettes, loot tables, level locks, and `.nbt` structures directly at runtime. There are no hardcoded item tables, so configuration updates take effect automatically.

---

## Visual Overview & Feature Walkthrough

### 1. Three-Column Vault Resource Explorer

![Vault Resource Explorer](docs/images/explorer-en.png)

Press **`K`** anywhere (or hover an item in any inventory/container/JEI and press **`K`**) to open the three-column master-detail explorer:

- **Left Column — Instant Item Search**:
  - Supports **localized names, registry IDs, `@mod` filtering**, and **Chinese Pinyin** (full Pinyin, initials like `bzh` / `zsk`, polyphones, `ü → v/u`, and mixed input).
  - Quick toggle pills let you switch between **All** indexed Vault items, items currently in your **Inventory (`Inv`)**, or **Tracked (`★N`)** items.
- **Center Column — Ranked Vault Themes**:
  - Ranks every Vault theme where the selected item appears by **Average Yield per Room** or **Find Chance per Room**.
  - Shows each theme's official color stripe, category tag (`Classic` / `Raw` / `Architect`), probability bar, and matching room count.
  - When you are currently inside a Vault, your active theme is highlighted with a green **`Now`** badge.
  - The **`Hide Rare <1%`** toggle filters out noise from themes where an item only appears via ultra-rare Omega rooms.
- **Right Column — Matching Rooms & Interactive Minimap**:
  - Lists every matching room inside the selected theme with room category tags (`Common`, `Challenge`, `Omega`, `Raw`, `Start`), room spawn weight, source breakdown (`Built-in`, `Room Props`, `Chests`, `Mining`), exact palette retention math (e.g. `~13.0/room (39 placed, 33% kept)`), and `Y` elevation range.
  - Clicking any room loads its real `.nbt` blueprint in the bottom-right minimap with pink markers pinpointing target blocks or placeholder spots.
- **Automatic Vault Level Sync**:
  - **Outside a Vault**: automatically syncs to your **Player Vault Level** (`Player Lv.XX`).
  - **Inside a Vault**: automatically switches to the **Active Vault Level** (`Vault Lv.XX`).
  - Use **`-` / `+`** (hold `Shift` for `±1`) at any time to preview unlocks and loot tables for any level (`0–100`), and click the level pill to snap right back to auto-sync.

---

### 2. Dedicated `★ Tracked` Management Tab

![Tracked Items Management Tab](docs/images/tracked-en.png)

Switch to the **`★ Tracked`** tab in the header bar (or run `/vrf tracked`) to manage everything related to item tracking in one workspace:

- **Up to 5 Tracked Targets**: Saved automatically to `config/vaultresourcefinder_tracked.json` and restored across sessions.
- **Centralized Control Strip**: Shows your active Vault or Player level context on the left, with one-click toggles on the right for **`HUD`**, **`3D`**, **`Ping`**, **`Preview`** (Overworld testing mode), and **`Clear All`**.
- **Rich Item Cards**:
  - Live status badges (`Here ×21`, `Next ×4`, `In this Vault · 94.2%`, or `Not in regular rooms here`).
  - Top 3 recommended Vault themes at the selected level.
  - Transparent radar watch targets showing the exact world blocks and Vault chests scanned for that item.
  - Per-item **`↑` / `↓`** priority controls (sets display order in the in-Vault HUD), **`Inspect`** (jumps back to Search with the item selected), and **`Remove`**.

---

### 3. Real-Time In-Vault Room Radar, HUD & 3D Markers

![In-Vault Tracker HUD and 3D Markers](docs/images/tracker-hud-en.png)

Once you enter a Vault with tracked items enabled, Vault Resource Finder provides three layers of non-intrusive guidance:

1. **Vault Entry Briefing**: Reads the active Vault theme and level on entry and prints a concise summary in chat telling you which tracked items can spawn in this Vault and which room types to look out for.
2. **Low-Overhead Room Radar & Compact HUD**: Scans a 5-chunk radius every 0.5 seconds using Minecraft's native chunk-section palette pre-check (`LevelChunkSection.maybeHas`), grouping matches by Vault room grid cells:
   - **Current Room Hit**: Plays a gentle chime (optional), displays a discovery banner, and shows a live 8-way direction arrow (`↑ ↗ → ...`), distance, and vertical offset (e.g. `+9m up` for ceiling Spore Blossoms).
   - **Adjacent Room Alert**: Points toward loaded neighboring rooms containing a tracked block or ore (e.g. `↗ Front-Right room · ~42m`).
   - **Automatic Ore & Chest Mapping**: Tracking mined drops (e.g. `Diamond`, `Larimar Gem`, `Glow Berries`) automatically watches their source ore/plant blocks; tracking chest loot highlights the exact Vault chest types that can drop it (`Living`, `Gilded`, `Ornate`, `Wooden`, `Digsite Sand`, etc.).
3. **Optional 3D Wireframe Markers**: Renders soft 3D outlines around discovered blocks and chests inside your current room so ceiling or recessed targets are easy to spot.

> **Client-side boundary:** Vault Hunters 3 servers do not sync distant ungenerated/unloaded rooms or seeds to clients, so the radar detects targets once their room chunks are loaded (current and adjacent rooms).

---

### 4. Vanilla-Style JEI Integration & Dual-View Room Minimap

![JEI Integration and Dual-View Minimap](docs/images/jei-en.png)

- **JEI "Vault Sources" Tab**: When JEI is installed, pressing **`R`** on any Vault-obtainable item shows a vanilla beveled light-gray **"Vault Sources"** recipe tab with the top 4 Vault themes, key rooms, and direct **`Open Explorer & Map ↗`** and **`☆ Track`** buttons. If JEI is absent, this integration is cleanly skipped.
- **Dual-View `.nbt` Room Minimap**: Click the room preview in the explorer to toggle between:
  - **Top View (Roof Stripped)** — automatically peels away the solid ceiling shell to expose interior corridors and target coordinates.
  - **Side Cross-Section** — shows the vertical `Y` profile of the room so you immediately know whether to look near the floor, mid-level, or ceiling.

---

## Controls & Commands

| Input / Command | Action |
| --- | --- |
| **`K`** *(rebindable)* | Open Vault Resource Finder; hover any item in inventory/containers/JEI and press `K` for direct lookup |
| **`Ctrl + F`** *(in UI)* | Jump to Search tab and focus the search bar |
| **`↑` / `↓`** *(in Search)* | Navigate through filtered items |
| `/vrf` or `/vaultfinder` | Open the Resource Search tab |
| `/vrf tracked` or `/vrf manage` | Open the `★ Tracked` management tab directly |
| `/vrf <query>` | Open Search pre-filled with a name, ID, or Pinyin query (e.g. `/vrf diamond_ore`) |
| `/vrf track` | Toggle tracking for the item held in your main hand |
| `/vrf untrack` | Clear all tracked items |
| `/vrf hud` | Toggle the right-side in-Vault tracker HUD |
| `/vrf hud test` | Toggle Overworld preview mode to test the radar & 3D markers outside a Vault |
| `/vrf marker` | Toggle 3D wireframe room markers |
| `/vrf sound` | Toggle room discovery chime |
| `/vrf reload` | Clear structure cache and reload `config/the_vault/gen/` |

---

## Installation & Configuration

1. **Client-side only** (`displayTest="IGNORE_ALL_VERSION"`): multiplayer servers do **not** need this mod installed.
2. Download the latest `vaultresourcefinder-1.18.2-*.jar` from [Releases](https://github.com/AhDaii/vault-resource-finder/releases) and drop it into your client's `mods/` directory.
3. On first launch, the mod scans `config/the_vault/gen/` in the background and saves a fingerprinted binary cache at `config/vaultresourcefinder_nbt_cache.dat` (~0.3s load on subsequent launches; automatically invalidates whenever `.nbt` files change).
4. Tracked items and HUD/marker/chime preferences are saved to `config/vaultresourcefinder_tracked.json`.

---

## Building from Source

Requires **JDK 17**.

```bash
# Run unit tests and build the reobfuscated Mod JAR (output in build/libs/)
./gradlew build

# Optional: run full integration tests against a local config/the_vault/gen directory
./gradlew test -Dvrf.test.genDir="/path/to/config/the_vault/gen"
```

---

## License

[MIT](LICENSE)
