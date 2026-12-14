# PiDialogs — Pixel-Addressed Custom Dialog UI & GUI-Width Scaler

For ready-to-edit screens, use [PiCore Custom Dialog Menu](tools/picore-custom-dialog-menu/SKILL.md). The current Twilight Arcade kit includes the original sprite atlas, five JSON examples, an offline preview renderer and a Java generator.

`org.illustro.picore.dialog` (`modules.dialogs`, Bukkit service `PiDialogs`, or `PiCore.getInstance().getDialogs()`)

PiDialogs renders **full custom textured UI screens** inside Minecraft **1.21.6+** (Paper `1.21.11`, `26.2+`) using Paper's native Dialog API (`player.showDialog` + `PlayerCustomClickEvent`) — replacing chest menus with arbitrary pixel-addressed canvases, clickable cards, custom weapon/item art, stat bars, outlined text, live refresh, and **automatic Wide ↔ Compact shape adaptation**.

---

## 1. Architecture Overview

| Class | Role |
|---|---|
| `PiDialogs` | Public Bukkit service interface (`PiDialogs.service()`). |
| `PiDialogService` | Manages Dialog sessions, `PlayerCustomClickEvent` routing, 1s idle-zero refresh loop, `PiPacks` publishing, and Bedrock / ViaVersion (`>= 771`) compatibility checks. |
| `PiGlyphPack` | Compiles PNGs / `BufferedImage`s into a standard Minecraft resource pack (`assets/<ns>/textures/dialog/*`, `font/glyphs.json`, `font/offset.json`, `font/text/y<N>.json`), splitting oversized textures into ≤252 px tiles with reproducible SHA-1 hashes. |
| `PiDialogCanvas` | Pixel-addressed 2D drawing API (`image`, `text`, `runs`, `outlined`, `centered`, `right`, `button`) emitting a single Adventure `Component` with binary power-of-2 negative/positive space shifts (`1..1024 px`). |
| `PiDialogActions` | Per-render session token map binding `ClickEvent.custom(picore:dialog, ...)` to Java `Consumer<Player>` callbacks with automatic click sound & player-thread dispatch. |
| `PiDialogView` | Immutable screen descriptor: title, `PiDialogCanvas`, `PiDialogActions`, footer `ActionButton`s, and column count. |
| `PiDialogFont` | Pixel-exact ASCII bitmap font metrics (`dialog/font/ascii.json` + `ascii.png`). |
| `PiDialogScaler` | Server-side client GUI-width detector (inspired by `kScaler`): embeds a core `rendertype_text` / `text` shader probe (`2.0 / ProjMat[0][0] < threshold`) + PacketEvents ping/pong frame-time A/B sampling, persisted in player PDC with optional manual Wide/Compact override. |

---

## 2. How Adaptive Shape Detection Works (`PiDialogScaler`)

1. The resource pack ships a tiny core text shader overlay (`picore_scaler_75` for 1.21.11 `rendertype_text`, `picore_scaler_88` for 26.2+ `text`) that preserves MorphicGames's `mg_anchor` BossBar edge-anchoring shader.
2. When a player opens an adaptive dialog, call:
   ```java
   dialogs.probeWidth(player, "myui", 560, p -> redrawIfOpen(p));
   ```
3. `PiDialogScaler` sends an invisible action-bar marker glyph whose RGB encodes `(side: NARROW=241 / WIDE=242, threshold = G * 4, stallStrength = B)`. On a match, the shader stalls the GPU briefly before `discard;`.
4. Rapid PacketEvents `PING`/`PONG` bursts measure the frame-time delta between NARROW and WIDE blocks and persist the result in the player's PDC (`picore:ui_scale_fit`).
5. Your screen checks `dialogs.isNarrow(player)` and draws either the **WIDE** layout (e.g., `460×248` dual-pane) or the **COMPACT** layout (e.g., `300×238` stacked), and can also expose a footer button calling `dialogs.setNarrowOverride(player, !compact)` for instant manual toggling.

> [!NOTE]
> **Minecraft 26.2+ `pack.mcmeta` rule:** Pack format `65+` rejects the legacy `"formats"` array inside `overlays.entries`. `PiGlyphPack.addOverlay(dir, min, max)` automatically omits `"formats"` when `min >= 65` and emits `"min_format"` + `"max_format"` only.

---

## 3. Quick Start (Java API)

### Step 1 — Build & Prime Your `PiGlyphPack` Once
Textures can be **external PNGs** (loaded from disk, plugin resources, or another pack) or **procedural `BufferedImage`s** drawn with `Graphics2D`.

```java
PiGlyphPack pack = new PiGlyphPack("myhub");
pack.putPng("bg.png", loadResourceBytes("ui/bg.png"));
pack.putPng("btn_play.png", loadResourceBytes("ui/btn_play.png"));

// Prime every (texture, y, height) and every text row y before sealing:
for (int y = 0; y <= 240; y++) pack.textFont(y);
pack.glyphs("bg.png", 0, null);
pack.glyphs("btn_play.png", 180, null);
pack.seal();
```

### Step 2 — Draw & Show a Dialog
```java
PiDialogs dialogs = PiDialogs.service();
if (dialogs == null || !dialogs.supports(player)) {
    openChestFallback(player); // Bedrock or < 1.21.6
    return;
}

PiDialogActions actions = dialogs.actions();
PiDialogCanvas c = new PiDialogCanvas(pack, 420, 220);

c.image("bg.png", 0, 0);
c.outlinedCentered("SERVER HUB", 210, 12, TextColor.color(255, 196, 61), TextColor.color(12, 16, 24), true, null);
c.button("btn_play.png", 134, 180, "JOIN SURVIVAL", TextColor.color(44, 229, 155),
        actions.on(p -> {
            dialogs.close(p);
            p.performCommand("server survival");
        }), null);

List<PiDialogView.FooterButton> footer = List.of(
        PiDialogView.FooterButton.close(Component.text("Close"), 80)
);
dialogs.show(player, new PiDialogView(Component.text("SERVER HUB"), c, actions, footer, 1));
```

---

## 4. Delivering Textures (Works with ANY Resource Pack Setup)

Because `PiGlyphPack.toZipBytes(...)` produces **100% standard vanilla Minecraft pack files** (`assets/<ns>/textures/dialog/*.png` + `assets/<ns>/font/*.json`), you can ship those assets through **whichever pack host your server already uses**:

| Delivery Mode | How It Works | Reload on Open? | Best For |
|---|---|---|---|
| **1. ItemsAdder** | Extract `assets/<ns>/**` from the generated zip into `plugins/ItemsAdder/contents/<ns>/resourcepack/assets/<ns>/` and run `/iazip`. | **0 ms (none)** — loaded at join with IA pack | Survival / Lobby / SMP servers already running ItemsAdder |
| **2. Nexo / Oraxen** | Drop the generated zip into `plugins/Nexo/pack/external_packs/<ns>_dialogs.zip` and run `/nexo reload pack`. | **0 ms (none)** — merged into Nexo pack | Servers already running Nexo or Oraxen |
| **3. Merged Game Pack** *(used by Gun FFA)* | Extract `assets/<ns>/**` into your game's pack staging folder (e.g., `src/main/packs/guns/assets/mgarmory/`). | **0 ms (none)** — loaded when entering the game | Minigame packs like `MorphicGames` (`guns.zip`) |
| **4. `PiPacks` Auto-Host** | Call `dialogs.registerPack(plugin, id, pack, desc)` and `dialogs.ensurePack(player, plugin, id)`. | 1× per session (SHA-1 cached) | Standalone servers / rapid local prototyping with no IA or Nexo |
| **5. Vanilla `server.properties` Pack** | Merge `assets/<ns>/**` directly into your main server resource pack zip. | **0 ms (none)** | Pure Paper servers without any pack plugin |

> [!TIP]
> **Using existing ItemsAdder / Nexo PNG art:** You don't have to redraw icons! Just read your existing PNG files from `plugins/ItemsAdder/contents/...` or `plugins/Nexo/pack/...` into `pack.putPng(...)`, prime your layout, and write the resulting `assets/<ns>/` back into ItemsAdder/Nexo once — `PiGlyphPack` automatically handles tiling, padding, vertical ascent alignment, and negative-space offset fonts.

---

## 5. Reference Implementation

See `MorphicGames` [GunArmoryDialog.java](file:///D:/servereer/plugin_customized/morphicgames/source/src/main/java/dev/servereer/morphicgames/menu/GunArmoryDialog.java) for a full production example featuring:
- Dual adaptive shapes (**WIDE `460×248`** vs **COMPACT `300×238`**) with automatic GUI-width detection + manual toggle.
- Procedural `Graphics2D` carbon-glass panels, glowing cards, and quantized stat bars combined with real weapon silhouettes extracted from `guns.zip`.
- Zero-reload bundled mode (detects `assets/mgarmory/font/glyphs.json` inside `guns.zip`) with automatic fallback to `PiPacks` or classic chest `GunShopMenu`.
