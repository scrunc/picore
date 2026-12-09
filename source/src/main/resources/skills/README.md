# PiSkills kits

A kit is a folder here (or in a plugin's own `skills/` folder): `<kit>/kit.yml`, `<kit>/skills.yml`, optional
`<kit>/hud.yml` + `<kit>/advances.properties`. Kits load the first time a game uses them and unload after
`skills.idle-unload-seconds` unused. Check one with `/picore skills check <kit>`; `/picore skills` shows what's loaded.

Full working examples: Morphic Games' `plugins/MorphicGames/skills/` (awakened_gunslinger, storm_ronin, lunar_warden,
umbral_blade). The complete guide (asset pipeline, wiring, gotchas) is `ai-directions/piskills.md` in the servereer repo.

## kit.yml

`fx-palette: fire|frost|arcane|toxic|holy|shadow|storm|blood|earth|wind` sets the default palette for `fx` steps.
```yaml
name: "&6&lMy Kit"
models: {prefix: mypack, zip: models.zip}   # models are "mypack:<id>"; zip = compiled BbModel pack this kit loads itself (optional)
sounds: {namespace: mypack}                  # custom sounds "mypack:<key>"
near-range: 120                              # how far near.* (HUD opponent) looks
held-slot: 4                                 # slot the weapon sits in
lock-hotbar: true                            # number keys cast the item in that slot, the held slot never changes
idle-feed: "&7Keys 1-4 cast skills"
vars: {stage: 0, overheat: 0}                # per-caster numbers; "cast" (channel lock) is built in
scaling: {steps: [[3, 0.8], [9, 1.0]], else: 1.2}   # damage x by distance when a damage step says scaled: true
statuses:
  burn: {every: 15, damage: 0.8, particle: flame, vfx: {model: vfx_flame, state: animation, offset-y: 0.2}, on-tick: [steps]}
bindings: {left: primary, right: primary, shift_right: dash, swap: ultimate, drop: reload}
items:
  4: {cast: primary, material: STONE_SWORD, model: blade, name: "...", lore: ["..."], plain-lore: ["..."],
      card: 0, footer: "...", unbreakable: true}
  0: {cast: dash, material: FEATHER, model: icon_dash}          # name defaults to the skill's name
```
`lore` is used with the pack (and drawn as a tooltip card when `card:` and a HUD exist), `plain-lore` without it.

## skills.yml
```yaml
dash:
  name: "&bDash"
  cooldown: 100             # ticks (an expression is fine)
  requires: "now >= var.next"   # silent gate (fire rate ...)
  ignore-lock: false        # true = castable while channelling
  feed: "&eCast: &f{$skill}"    # "" keeps the feed line
  steps:
    - lunge: {forward: 1.2, up: 0.1}
```

### Steps (one key per list entry; nested lists may wait, the rest continues after them)
| step | fields |
|---|---|
| `wait: N` | ticks |
| `stop` | ends the skill |
| `sound` | `key` (custom, pack only), `vanilla` (everyone else), `volume`, `pitch`, `at` |
| `vfx` | `name` (removable with detach), `model`, `state` (or a list = random; `"shot_{i+1}"` ok), `at`, `face: look`, `follow: target/self`, `offset: [x,y,z]`, `ticks`, `scale` |
| `attach` / `detach` | model on the caster: `name`, `model`, `state`, `offset`, `ticks` (0 = until detach) |
| `lunge` | `forward`, `up`, `on: self/target` |
| `potion` | `effect`, `ticks`, `amp`, `on: self/target` |
| `set` | `{var: x, value: expr}` or `{x: expr, y: expr}` (all read before any write) |
| `lock: N` | caster can't cast other skills for N ticks |
| `cooldown` | `{skill: id, ticks: N}` (no skill = this one) |
| `message` / `feed` | action-bar text / HUD feed line (templates) |
| `repeat` | `times`, `every` (ticks between), `steps` - `i` = iteration |
| `if` | `cond`, `then`, `else` |
| `switch` | `value`, `cases: {0: [...], 1: [...]}`, `default` |
| `call: skill` | runs another skill's steps (no cooldown / gates) - for shared bullets, hit effects |
| `heal` / `invuln: N` / `nofall: N` | heal (`{amount, on}`), no damage / no fall damage for N ticks |
| `save-pos` | `{var: name, at}` -> vars `name_x/_y/_z` (persist across casts; read back as location `var.name`) |
| `teleport` | `{to: <location>, face: keep\|target}` (won't blink into blocks) |
| `model-swap` | `{slot, model}` re-skins a kit item (weapon per mode) |
| `target` | `nearest: range`, `from`, `optional: true`, `else: [...]` (then stop) |
| `point` | `at: <location>`, `save: name` (read back as `saved.name`) |
| `ray` | hitscan: `range`, `radius`, `yaw: [0, 20, -20]`, `start`, `line: [#from, #to]`, `on-hit`, `on-end` |
| `projectile` | `from` (location), `yaw: [...]`, `speed`, `range`, `radius`, `model`, `state`, `start`, `scale`, `trail`, `on-hit`, `on-block`, `on-impact`, `fx: {type, radius, length, palette}` |
| `area` | `at`, `radius`, `limit`, `steps` (run per victim with `target` set); `skip-target: true`, `push-from: centre` |
| `damage` | `amount` (or `damage: 4`), `scaled: true`, `knockback`, `lift` |
| `status` | `id`, `ticks`, `on: target/self` |
| `particle` | `type`, `at`, `count`, `spread`, `speed` |
| `line` | particle line `from` -> `to`, `colors: [#a, #b]` |
| `fx` | shader spell effect (PiCore 1.10.0+, ADR 0132/0133): `type` (bolt burst beam arc nova pillar wall dome vortex sigil aura rift cone crescent meteor cloud), `at`, `to` (two-point types), `radius`, `height`, `ticks` (0 = until `fx-stop`), `palette` (default kit `fx-palette`), `follow: self\|target`, `face: look\|target` (wall/rift), `priority` 0-3, `name`. No provider/slot -> palette dust |
| `fx-stop` | `fx-stop: <name>` removes a named effect |
| `blocks` | temporary wall: `at`, `width` (<=9), `height` (<=6), `material`, `ticks`; fills air only, never inside an entity, always restored (expiry or session close) |

### Locations (`at`, `from`, `to`)
`self`, `eye`, `target`, `target_eye`, `point` (last hit / area / point step), `aim` (block looked at, `range`),
`saved.<name>`, `var.<name>`, `behind_target` - or a map `{from: eye, forward: 1, up: 0.5, side: 0, random: 3, flat: true, snap: true, range: 20}`.

### Expressions (any number field, `when`, `cond`, `requires`)
`now`, `i`, `hp`, `maxhp`, `dealt`, `casting`, `var.x` / `x`, `left.x` (= max(0, x - now)), `cd.skill`, `cdmax.skill`,
`ready.skill`, `has.target`, `target.hp`, `target.maxhp`, `target.dist`, `hit` (on-hit amount), `self.x/y/z`, `point.x/y/z`, `has.near`, `near.hp`, `near.dist`, `dist`, `scale(d)`;
operators `?: || && ! == != < <= > >= + - * / %`; functions `min max abs floor ceil round clamp rand randint`.

### Text templates
`{expr}` (integer) or `{expr|%.1f}`; strings `{$name} {$target} {$near} {$feed} {$skill} {$skill.<id>.name} {$hook.<key>}`.

## hud.yml
Two BossBar panels built from a custom font (see Morphic Games' `awakened_gunslinger/hud.yml`):
`font`, `line-font` (`{n}` = line), `advances`, `space: [pos, neg]`, `edge`, `panel-width`, `every` (ticks),
`tooltip: {base, lines, gap}`, `left:` / `right:` element lists:
`{glyph: 0xE100, index: expr, adv: 177, x: 0, when: expr}`, `{text: "...", line: 0, x: 45, align: left/right/center, fit: px, when: expr}`,
`{for: {each: [a, b], x: [11, 43]}, do: [...]}` (`$s` = item, `$i` = index).
