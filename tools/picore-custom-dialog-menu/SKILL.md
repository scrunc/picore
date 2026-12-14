---
name: picore-custom-dialog-menu
description: Build and preview PiCore custom dialog menus in the current Twilight Arcade theme. Use for PiDialogs, kit showcases, portal and route pickers, or companion TAB and scoreboard glyphs in this Minecraft workspace.
---

# PiCore Custom Dialog Menu

Use **Twilight Arcade** as the current default unless the user requests a different theme. This toolkit works offline. Run the commands below from the folder containing this file. The source workspace path is `plugin_customized/picore/tools/picore-custom-dialog-menu`.

## Start here

1. Inspect the closest reference PNG. Copy its JSON to a new file, change the Java class name, and edit that copy. Preserve the original references. For a new menu start with [starter.json](examples/starter.json) and the [Rewards preview](references/RewardMenu.png).
2. Use Python 3.10+ and Pillow. The reference bake used Python 3.12 with Pillow 12.2.0. No server, API key or model service is needed.
3. Run `python scripts/menu.py path/to/my-menu.json`. With no paths the command builds all five examples. Read [the integration guide](references/integration.md) before wiring Java.
4. Open `build/<Name>/preview.png`. Check silhouettes, click targets, text, hover intent, locked states and contrast. Correct the JSON or source art and regenerate. Keep sample data out of real transactions.
5. Wire the generated canvas into the target plugin. Preserve its permission checks, economy, existing player choices and fallback UI. Verify the packaged resources and report which checks were actually run. Publishing, changing live files and restarting servers are separate tasks.

| Screen | Source | Target appearance |
|---|---|---|
| Portal hub with looping eclipse | [hub](examples/hub.json) | [animation](references/PortalHub.gif) |
| Command tabs and direct shape choices | [routes](examples/routes.json) | [picker](references/PortalRoutes.png) |
| Two utility kits and five rank kits | [kits](examples/kits.json) | [cases](references/KitCases.png) |
| Read-only item grid with separate Claim | [showcase](examples/showcase.json) | [rewards](references/KitShowcase.png) |
| Companion HUD artwork | [generator](scripts/hud.py) | [badges](references/ranks.png) and [scoreboard](references/scoreboard.png) |

## Keep the art direction consistent

- Use the supplied 420 x 236 logical canvas and bitmap text. A preview pixel is doubled for viewing. Keep controls inside the 13 px side gutters. Give the illustration more room than the caption.
- Use dark ink #100F24, deep violet #1A1836, stepped sunset bands and angular skyline silhouettes. Use slanted uppercase headings, crisp highlights, outlined objects and small hard shadows. Keep body text short and in normal case.
- Use turquoise for available choices, gold for emphasis, coral for locked states and pale blue for secondary text. Pair color with a word, icon or checkmark. Keep the mature arcade style. Skip mascots, smiley objects, bubble lettering and rainbows.
- Leave menus unbranded. For scoreboard work preserve the configured title and address unless asked to change them.
- Preview before claiming or spending. Keep locked items inspectable when the server allows previews. Provide a direct selection and a visible way back. Apply a single click handler to the artwork and every overlapping label.
- Reuse sprites and font rows. Prefer a small accent loop to full-screen animation. Provide a static first frame for unsupported clients. Keep the preview GIF out of game resources.

## Prompt for Gemini or Claude

> Use PiCore Custom Dialog Menu and the current Twilight Arcade theme. Read SKILL.md and references/integration.md. Build a new [feature] screen from the closest example. Keep its existing permissions and behavior. Generate the preview and Java, inspect the PNG, and test the pack. Show me the result before any deployment.

