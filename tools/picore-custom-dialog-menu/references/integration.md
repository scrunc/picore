# Editing and integrating a menu

## Layout contract

Each UTF-8 JSON file has a unique Java class `name` and an ordered list of `layers`. Later layers draw on top. The generator emits one class in package `arcade`, referenced PNGs only and an offline preview. Use a fresh `--out` directory when removing sprites to avoid carrying older files into a release.

```json
{"name":"TravelMenu","layers":[
  {"image":"station_picker","x":0,"y":0},
  {"text":"TRAVEL","x":210,"y":11,"max":180,"color":"gold","bold":true},
  {"image":"case_tall_tiara","x":173,"y":64,"action":"home"},
  {"image":"crest_daily","x":187,"y":67,"action":"home"},
  {"text":"Home","x":210,"y":122,"max":64,"bold":true,"action":"home"},
  {"text":"Ready","x":210,"y":136,"max":64,"key":"status","action":"home","color":"green"}
]}
```

- Images use top-left coordinates. Text uses its horizontal center and top Y. `max` is the whole text width in logical pixels, including the shadow. The generator checks sample text with the actual bundled font. Long live values can clip, so test long names and balances.
- Set `color` to white, sky, gold, mint, green, rose, slate or six hex digits without #. `bold` defaults to false. `key` selects runtime text and optional color overrides. Bind all player-dependent keys. The JSON literals are preview defaults.
- `action` indexes both the click map and the tooltip map. Either can be omitted at runtime. Use tooltip-only slots for items, for example `tips.put("slot0", item.asHoverEvent())`. Only supply a Claim handler when the player is eligible. Re-fetch the item and recheck cost, cooldown and permissions on the server when clicked. Preserve confirmation flows. Never execute commands read from a display label.
- For selectable artwork supply `"key":"state","variants":["kit_yes","kit_no"]` and a default image from the list. All variants must have the same dimensions. To disable a button, change its image, label and handler together.
- Use `"image":"eclipse0","frames":16` for the existing 10 fps loop. The generated boolean selects static or animated drawing. Set it true only for a compatible PiCore animation shader and client. The original hub uses protocol 774 or 776. Tag every frame including frame zero. Do not send tick-by-tick redraws.
- For new artwork, inspect `assets/portal-menu.txt`. Each line contains ID, width, height and original Y. The compiler primes each actual Y automatically. Use `python scripts/art.py` to rebuild the frozen source in `build/art`. The hub and kit headings are baked. To relabel them, edit the corresponding letters call in a copy of the generator, extend its stroke table for new characters, bake and inspect. For other titles use dynamic text on `station_picker`. To add a new sprite, call `start(w,h)`, draw with the existing helpers and `finish('my_tile',y)` before atlas assembly. Run `python scripts/menu.py --atlas build/art my-menu.json`. The original atlas stays untouched.

## Java handoff

For the starter, copy the contents of `build/RewardMenu/java` to the consumer's Java source root and the contents of `build/RewardMenu/resources` to its resource root. Retain the package and resource paths. Only use the classes you need. The consumer depends on the installed PiCore API and Paper's Adventure API. The generated code has no Python dependency.

1. Register `RewardMenu.install(pack)` with the consumer's existing PiGlyphPack during startup. Install all screens before the owner calls `pack.seal()` once. The compiler registers each image, Y row, variant and animation frame. Missing glyphs silently disappear after sealing. PiCore tiles images over 252 px automatically.
2. Use the consumer's existing merged pack lifecycle when available. In PixelUtilities see `gui/PuDialogUI.java` near `StationArt.install(p)` and its `openWithPack` entry point. Its existing installation already covers the current menus. Avoid installing a duplicate copy. For a new consumer create a unique namespace, register the sealed pack once through `dialogs.registerPack(owner,id,pack,description)`, then use `isPackLoaded` or await `ensurePack`. Handle failures and unsupported players with the existing inventory fallback. Return to the player thread before opening. Check that the player remains online.
3. See [RewardsExample.java](RewardsExample.java) for a compiling callback example. Get fresh actions for every render, bind handlers with `actions.on`, supply runtime text, color and tooltip maps, then call `dialogs.show`. Use the same actions object for the canvas and view. Back should restore page and selection. Keep preview and grant code separate.
4. Reuse the consumer's actual catalog ordering and item data. For more than seven kits or twelve rewards paginate on the server. The showcase is a visual example of one Monarch sheet. For changing item types use sprite variants or draw live slots following the reference implementation.

## Source map in this workspace

- PiCore API guide at `plugin_customized/picore/DIALOGS.md`. Authoritative classes live under `source/src/main/java/org/illustro/picore/dialog` in that repo.
- Production art source at `plugin_customized/pixelutilities/source/tools/portal_menu.py`. Consumer Java under `plugin_customized/pixelutilities/source/src/main/java/dev/servereer/pixelutilities/` includes `gui/StationArt.java`, `gui/StationPrints.java`, `entrance/EntranceDialog.java`, `kits/KitDialog.java` and `kits/KitMenuGUI.java`. These own the live business logic. This toolkit is a frozen visual reference. Changing a sample never updates a running server.
- Optional HUD export with `python scripts/hud.py` writes ten badge PNGs, fourteen scoreboard PNGs and two PiCore YAML files under `build/hud`. These use the default font, separate from dialog sprites. This sample uses namespace `arcade`, texture paths `assets/arcade/textures/font`, definitions under `glyphs`, 9 px height and 8 px ascent. Check the merged font and .glyph-map.yml before assigning U+E10A through U+E121. Reuse existing registrations where present. The original workspace already uses this range. The generated YAML does not edit TAB, player permissions or any server files.

## Test

Run `python scripts/check.py` to regenerate the five previews, compare their pixels with the references and exercise invalid inputs. Use the pinned Pillow version for reproducible bakes. In this workspace run `python scripts/check_java.py` from the toolkit folder for a Java smoke test with installed libraries. Elsewhere pass `--classpath` with PiCore, Paper and their dependencies. Alternatively compile `scripts/Check.java`, `references/RewardsExample.java` and all generated sources with PiCore and Paper on the classpath, then run `Check` with the generated resource roots included. These tests do not open Minecraft. For a live release verify the merged font, real glyph positions, pack fallback, keyboard close, locked and paid states, long strings and low GUI widths.

