# PiCore

**Universal Core Framework & Shared Spine for BMS Plugins**

PiCore provides the unified architecture for all custom plugins across the server:
- **`PixelProfiler`**
- **`Koth`**
- **`MachineConstruct`**
- **`MorphicGames`**
- **`MorphicTrials`**
- **`PixelUtilities`**

---

### Features

1. **Declarative Universal Menu Engine**
   - `PiMenu`: Fluent builder with automated border fills, background masks, and PDC security stamping.
   - `PiButton`: Declarative click handling (left, right, shift), interactive audio feedback, and permission gating.
   - `PiPaginatedMenu`: Mathematical pagination engine with sticky navigation footers.

2. **3-Tier Defense-in-Depth Menu Security (`PiMenuGuard`)**
   - **Tier 1:** Instant cancellation at `EventPriority.LOWEST` for all `PiMenuHolder` inventories.
   - **Tier 2:** Persistent Data Container (`picore:gui`) item stamping with `HIGHEST` backstop cancellation.
   - **Tier 3:** Packet-lag sweeper cleans player inventories on close or join if any item desyncs.

3. **Item Provenance & Audit Components**
   - `TouchChainComponent`: Player-head timeline visualizing chains of custody, transfer handoffs (`INVSEE_TAKE`, `INVSEE_GIVE`, `CONTAINER_WITHDRAW`), and timestamps.
   - `SightingMapComponent`: Spatial container map tracking chests, barrels, shulkers, and ender chests with coordinate history.

4. **Public Ecosystem Health Ledger & Admin Alerts (`ecosystem.json`)**
   - Reads `https://raw.githubusercontent.com/scrunc/picore/main/ecosystem.json` without requiring private tokens.
   - Auto-discovers running BMS modules and alerts server administrators on join and via `/picore gui`.
   - **Zero auto-downloads for private/premium plugins**: Admins/buyers obtain updates via their customer portal.

5. **PiMorph — Arena Morph Engine** (`org.illustro.picore.morph`, toggle `modules.morph`)
   - Animates a region from one captured block/display state into another, swapping only the cells that differ.
   - 14 bundled choreographies: sweep, meteor, spread, rift, veins, spiral, rain, life, collapse, shatter, and the rise family (eruption, geyser, upheaval, springup).
   - Style packs are plain YAML in `plugins/PiCore/morphs/` — drop in a file to add a style.
   - Consumers: `getServer().getServicesManager().load(PiMorph.class)` (or `PiCore.getInstance().getMorph()`), then build a `MorphGrid` and call `morph(...)`.

6. **PiAudio — Voice Chat Audio Bridge** (`org.illustro.picore.audio`, toggle `modules.audio`)
   - Locational and per-player (static) audio streams through [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat), with speech- or music-tuned encoding and live distance updates.
   - Holds the voice chat connection inside PiCore, so consumer plugins can be reloaded without losing audio.
   - `AudioTrack` decodes WAV and MP3 into 48 kHz mono frames; `AudioRing` is a PCM ring buffer for live sources.
   - `MediaTools` locates a shared `ffmpeg` / `yt-dlp` in `plugins/PiCore/bin/`, so one copy serves every plugin.
   - Simple Voice Chat is optional: without it the service stays registered and consumers simply play silent.

7. **PiDialogs — Pixel-Addressed Custom Dialog UI & GUI-Width Scaler** (`org.illustro.picore.dialog`, toggle `modules.dialogs`)
   - Renders full custom textured UI screens (cards, buttons, stat bars, weapon/item art, outlined text, live refresh) inside Paper 1.21.6+ native Dialogs (`player.showDialog` + `PlayerCustomClickEvent`), with automatic chest-menu fallback for Bedrock and older clients.
   - `PiGlyphPack` compiles external PNGs or procedural `BufferedImage` art into standard vanilla pack files (`assets/<ns>/textures/dialog/*` + `font/*.json`), deployable via **ItemsAdder**, **Nexo**, a **merged game pack**, or **`PiPacks`** auto-host.
   - `PiDialogScaler` detects client GUI width via a core text shader probe (`2.0 / ProjMat[0][0]`) + ping/pong frame-time A/B sampling so dialogs automatically adapt shape between **Wide** and **Compact** layouts.
   - See [DIALOGS.md](DIALOGS.md) for the full API reference and pack integration guide.

8. **PiCinematic v3 — Films** (`org.illustro.picore.cinematic`, toggle `modules.cinematic`) — PiCore 1.9.0
   - Films of shots in `plugins/PiCore/cinematics/<id>.yml`: orbit, constant-speed flyover, dolly/crane, pan, still; cut/fade/flash transitions with a black hold while chunks stream.
   - Vanilla lens: letterbox bars and smooth fades drawn by text displays riding the camera (no resource pack).
   - Per viewer, always undone: sunset sky time, weather, music, drifting particles, handheld sway, a chapter boss bar, typewriter subtitles (`{player}`, PlaceholderAPI), pop-in world labels and glowing outlines.
   - `/picore cinema list | play | info | stop | firstjoin`. Format reference: `docs/picore-cinematics-handbook.md` (ADR 0131). v2 files and the `Cinematic.builder` API are unchanged.

---

### Commands & Permissions

- `/picore status` (`picore.admin`) - Console and chat compatibility health report.
- `/picore check` (`picore.admin`) - Triggers an asynchronous re-fetch of `ecosystem.json`.
- `/picore gui` (`picore.admin`) - Interactive chest GUI showing module versions, release notes, and download notices.
- `/picore update` (`picore.admin`) - Stages PiCore core framework updates to `/plugins/update/PiCore.jar`.

---

### Building

```bash
mvn clean package
```
Generates `PiCore.jar`.

## License

PiCore is released under the [MIT License](LICENSE). Plugins built on PiCore (and that download it automatically) may be licensed differently; see each plugin's own licence.
