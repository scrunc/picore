# PiGlipho — Packless Sprite, Animation & Placeholder Encaser Engine

> **Zero resource pack required.** Built into **PiCore** for Minecraft **1.21.9+** (Paper 1.21.11 / 26.2+). On older servers the icons are left out and the rest of PiCore works as usual.
> Works natively in **TAB v6.2+**, **PixelProfiler**, **PixelUtilities**, **MorphicGames**, **PixelKOTH**, scoreboards, nametags, holograms, dialogs, and chat via `<head_texture:HASH>` + Adventure `ObjectContents.playerHead()`.

---

## 1. Quick Start

### In TAB (`plugins/TAB/groups.yml`, `config.yml`)
```yaml
# Plain sprited text
tabprefix: "%piglipho_pixeledge% "

# Gradient + Bangladesh flag icon
tabprefix: "%piglipho_#ffffff:#bbbbbb_:bd:Pixeledge% "

# Live animated rainbow wave + player's own chosen flag + player's own name
tabprefix: "%piglipho_~wave_$soulfire_:flag:{player_name}% "

# One-line reusable encaser (defined in plugins/PiCore/piglipho.yml)
tabprefix: "%piglipho_e:customname_1_vip% "

# Group-aware encaser — ONE line in _DEFAULT_ handles every rank!
tabprefix: "%piglipho_e:rank_badge% "
```

> **Tip for live animations in TAB:** Add a fast refresh interval in `plugins/TAB/config.yml` under `placeholder-refresh-intervals:` so `~wave`, `~glint`, `~rainbow`, and `anim:` animate smoothly with zero `animations.yml` boilerplate:
> ```yaml
> placeholder-refresh-intervals:
>   "%piglipho_~wave_$soulfire_:flag:{player_name}%": 150
>   "%piglipho_e:customname_1_vip%": 150
>   "%piglipho_e:rank_badge%": 150
> ```

---

## 2. Full Placeholder Syntax (`%piglipho_...%`)

```text
%piglipho_[~mode[:ms]_][@font_][#hex1:#hex2...|$palette_][+mods_]<text with :icons: and {papi}>%
```

Every leading modifier token is **optional** and can be combined in **any order** before the text:

| Prefix | Meaning | Examples |
|---|---|---|
| `~mode` or `~mode:ms` | Live wall-clock animation + optional frame interval (ms) | `~wave`, `~wave:120`, `~rev`, `~pingpong`, `~rainbow`, `~glint`, `~pulse`, `~duo`, `~wipe`, `~glitch`, `~typewriter`, `~comet`, `~scan`, `~sparkle`, `~flame`, `~decode`, `~scroll` (window size: `+w12`) |
| `@font` | Head letter font pack | `@white` *(default, best for RGB tinting)*, `@lettercube`, `@quartz`, `@oak`, `@rune` *(enchanting-table letters)*, `@plain` *(normal text, any symbol)*, or custom font from `piglipho.yml` |
| `#hex1:#hex2...` | 1–8 custom hex color stops | `#ffffff:#bbbbbb`, `#35E0D0:#4FA8E8:#8B5CF6` |
| `$palette` | Built-in or custom named palette | `$soulfire`, `$rainbow`, `$gold`, `$cyber`, `$fire`, `$aurora`, `$sakura`, `$ocean`, `$toxic`, `$bd`, `$ice`, `$blood`, `$sunset`, `$silver` |
| `+mod` | Layout / style modifier | `+gap` (space between heads), `+sc` (small-caps text with inline sprite icons), `+brackets` (`[ ... ]`), `+chevrons` (`« ... »`), `+glow` (neon shadow in the letter's colour), `+noshadow`, `+bold`, `+compact` (`1,234,567` → `1.2M`), `+w12` (scroll window) |
| `:icon#RRGGBB:` / `:icon*:` | Icon with its own tint / icon that follows the text's colours | `:spark#00ff88:`, `:gem*:` |
| `:item/<name>:` etc. | Any vanilla sprite, see section 3.1 | `:item/diamond_sword:`, `:block/fire_0:`, `:effect/speed:` |
| `:icon:` *(inside text)* | Inline 8×8 sprite icon anywhere in text | `:bd:Pixeledge`, `:crown:OWNER`, `:me:{player_name}`, `:flag:SoulsCraft` |
| `{placeholder}` *(inside text)* | Nested PlaceholderAPI resolution | `{player_name}`, `{vault_eco_balance_formatted}`, `{picore_s_...}` |

### Examples
- `%piglipho_pixeledge%` → white sprited `P I X E L E D G E`
- `%piglipho_#ffffff:#bbbbbb_:bd:Pixeledge%` → Bangladesh flag + silver-white gradient `P I X E L E D G E`
- `%piglipho_~glint:120_@quartz_$gold_:crown:OWNER%` → gold shimmering Quartz `OWNER` with crown
- `%piglipho_~wave_$soulfire_+sc_:bd:SoulsCraft%` → Bangladesh flag sprite + Soul-Fire gradient small-caps `ꜱᴏᴜʟꜱᴄʀᴀꜰᴛ`
- `%piglipho_~rainbow_:me:{player_name}%` → player's own face + rainbow-tinted sprited username

---

## 3. Non-Text Sprite & Head Rendering

Use `PiGlipho` anywhere you want crisp 8×8 packless icons, HUD widgets, or bars — no text required:

| Mode | Placeholder | Description |
|---|---|---|
| **Named icon** | `%piglipho_icon:bd%`, `%piglipho_icon:coin%`, `%piglipho_icon:crown%` | Any built-in or custom icon from `piglipho.yml` |
| **Per-player flag** | `%piglipho_icon:flag%` | Player's chosen flag (`/piglipho flag bd`) or permission `piglipho.flag.<code>`, falling back to `settings.default-flag` |
| **Player face** | `%piglipho_icon:me%` or `%piglipho_face:Notch%` | Renders the player's own head or any player's head (`<head:...>`) |
| **Raw head (with optional tint)** | `%piglipho_head:<hash_or_url_or_b64>%`<br>`%piglipho_head:#FFD200:<hash>%` | Renders any Mojang texture hash, URL, or Base64 string, optionally tinted with `#RRGGBB` |
| **Animated standalone sprite** | `%piglipho_anim:globe_spin%`, `%piglipho_anim:heart_beat%` | Cycles a frame list defined under `animations:` in `piglipho.yml` |
| **Sprite progress / HP bar** | `%piglipho_bar:{player_health}:20:heart:heart_empty:10%` | `bar:<value>:<max>:<filledIcon>:<emptyIcon>:<length>` — renders `length` filled/empty 8×8 icon sprites |
| **Half steps in a bar** | `%piglipho_bar:{player_health}:20:heart:heart_empty:10:heart_half%` | Optional 6th value: the half icon |
| **Vanilla HUD rows** | `%piglipho_hearts:{player_health}:{player_max_health}%`<br>`%piglipho_food:{player_food_level}%`, `%piglipho_armor:{player_armor}%`, `%piglipho_air:{player_remaining_air}:300%` | Real HUD icons with halves. Heart styles: `:hardcore`, `:gold`, `:frozen`, `:poisoned`, `:withered` |
| **Smooth meter** | `%piglipho_meter:{player_health}:20:12:$hp%` | Seamless gradient bar. Colours: a `$palette` or `#hex,#hex`. Add `:level` to colour the whole bar by how full it is |
| **Divider** | `%piglipho_line:16:cane_red,cane_white:200%`<br>`%piglipho_line:12:pastel_pink,pastel_blue%` | `line:<count>:<icons>[:<ms>]` repeats icons in a row. With a time the pattern runs along the line, negative runs left |
| **Item icon** | `%piglipho_item:diamond_sword%`, `:hand:` in text | Any item or block by id / whatever the player is holding (about 98% of items; chests, heads and shields have no flat texture) |
| **Ping** | `%piglipho_ping:{player_ping}%` | The vanilla signal bars |
| **Rotating text** | `%piglipho_cycle:3000:$gold_:crown:OWNER\|$cyber_:sword:PVP%` | One expression after the other, every N ms |

`{player_health}`, `{player_max_health}`, `{player_armor}`, `{player_food_level}`, `{player_remaining_air}`, `{player_level}` and `{player_ping}` work even without PlaceholderAPI's Player expansion.

### 3.1 Vanilla sprites (2,677 on 1.21.11, 2,894 on 26.2)

Any flat vanilla texture works as an icon: `item/`, `block/`, `gui/`, `effect/`, `particle/` and `map/` paths. Find them with `/piglipho browse sword` (hover for the name, click to copy).

- **Nothing to download.** The player already has the texture, so there is no skin loading and no blank head.
- **Small packets.** One sprite is about 90 bytes, one head about 280. Ten `@rune` letters are about 730 bytes, ten head letters about 2,400. Prefer sprites, `@rune`, `@plain` or `+sc` for anything that animates in TAB for many players.
- **Free animation.** `:fire:`, `:lava:`, `:portal:`, `:soulfire:`, `:campfire:`, `:magma:`, `:sculk:` and `:lantern:` move on the client without a refresh interval.
- **Your own pack:** `sprite:<atlas>:<key>` in `icons:` reaches sprites of a resource pack, e.g. `my_logo: "sprite:gui:mypack:logo"`.

---

## 4. Placeholder Encasers (`plugins/PiCore/piglipho.yml`)

Encasers let you define complex sprited templates **once** in `plugins/PiCore/piglipho.yml` and call them with a short placeholder anywhere on the server.

```yaml
encasers:
  # 1. Direct player-aware encaser
  customname_1_vip: "%piglipho_~wave_$gold_:crown:{player_name}%"
  customname_2_soul: "%piglipho_~wave_$soulfire_:flag:{player_name}%"

  # 2. Mixed HUD encaser (sprite icon + normal PAPI placeholders)
  hud_balance: "%piglipho_icon:coin% &#5CFC76$%vault_eco_balance_formatted%"
  hud_hearts: "%piglipho_bar:{player_health}:20:heart:heart_empty:10%"

  # 3. Parameterized encaser ({0}, {1}, ... passed at call time)
  vip_wrap: "%piglipho_~wave_$gold_:crown:{0}%"
  bd_wrap: "%piglipho_#ffffff:#bbbbbb_:bd:{0}%"

  # 4. Group-aware encaser (auto-selects by LuckPerms/Vault primary group)
  rank_badge:
    by-group:
      owner: "%piglipho_~glint_$gold_:crown:OWNER%"
      gamemaster: "%piglipho_~wave_$rainbow_:star:GAMEMASTER%"
      vip: "%piglipho_~wave_$soulfire_:diamond:VIP%"
      default: "%piglipho_icon:flag%"
```

### Calling Encasers
- **Explicit:** `%piglipho_e:customname_1_vip%`
- **Shorthand:** `%piglipho_customname_1_vip%` *(auto-checks `encasers:` before treating as literal text)*
- **Parameterized:** `%piglipho_e:vip_wrap:{player_name}%` or `%piglipho_e:bd_wrap:Pixeledge%`
- **Arguments with icons:** separate with `|` instead of `:`, e.g. `%piglipho_e:vip_wrap|:bd: Pixeledge%`
- **Group-aware:** `%piglipho_e:rank_badge%`

---

## 5. Built-In Assets

### Fonts (`@font`)
- `white` *(default — pure white blocks, best for vivid RGB hex tinting)*
- `lettercube` *(multicolour candy cubes; use it without a tint)*
- `quartz` *(bright marble-white)*
- `oak` *(warm oak wood)*

**Colour and material fonts**, with letters, digits, punctuation and symbols. Use them without a tint:
`@birch`, `@black`, `@blue`, `@brown`, `@cherry`, `@cobblestone`, `@cyan`, `@diamond`, `@forest`, `@geode`, `@gold`, `@gray`, `@green`, `@ice`, `@lightblue`, `@lime`, `@magenta`, `@orange`, `@pink`, `@plush`, `@pumpkin`, `@purple`, `@rainbow`, `@red`, `@redstone`, `@sculk`, `@watermelon`, `@yellow`

**Single glyphs as icons:** `:<font>/<glyph>:`, e.g. `:red/7:`, `:gold/15:`, `:ice/up:`, `:white/heart#ff5577:`
- Numbers `0` to `25` and letters `a` to `z`
- `up`, `down`, `left`, `right`, `left_up`, `left_down`, `right_up`, `right_down`, `forward`, `backward`, `refresh`, `check`, `heart`, `note`, `male`, `female`, `blank`
- Zodiac: `aries`, `taurus`, `gemini`, `cancer`, `leo`, `virgo`, `libra`, `scorpio`, `sagittarius`, `capricorn`, `aquarius`, `pisces`
- A few fonts miss some symbols; `/piglipho browse gold/` shows what a font has.

### Head pack: 313 emojis, cubes, gems and more, 155 flags
Browse and copy with `/piglipho emojis` and `/piglipho icons <group>`.

- **Emoji:** `:grin:`, `:grinning:`, `:beaming:`, `:joy:`, `:rofl:`, `:smile:`, `:slight_smile:`, `:smiley:`, `:blush:`, `:angel:`, `:adore:`, `:heart_eyes:`, `:starstruck:`, `:kissing_heart:`, `:kissing:`, `:yum:`, `:tongue:`, `:wink_tongue:`, `:zany:`, `:money_mouth:`, `:hug:`, `:shush:`, `:thinking:`, `:zipper:`, `:raised_eyebrow:`, `:neutral:`, `:expressionless:`, `:no_mouth:`, `:dotted_face:`, `:smirk:`, `:unamused:`, `:rolling_eyes:`, `:grimace:`, `:exhale:`, `:lying:`, `:relieved:`, `:pensive:`, `:sleepy:`, `:drool:`, `:sleeping:`, `:mask:`, `:thermometer:`, `:bandage:`, `:sick:`, `:vomit:`, `:sneeze:`, `:hot:`, `:cold:`, `:woozy:`, `:dizzy:`, `:mind_blown:`, `:cowboy:`, `:party:`, `:disguise:`, `:sunglasses:`, `:nerd:`, `:monocle:`, `:confused:`, `:diagonal_mouth:`, `:worried:`, `:frown:`, `:open_mouth:`, `:hushed:`, `:astonished:`, `:flushed:`, `:pleading:`, `:holding_tears:`, `:frown_open:`, `:anguished:`, `:fearful:`, `:anxious:`, `:sad_relieved:`, `:cry:`, `:sob:`, `:scream:`, `:confounded:`, `:persevere:`, `:disappointed:`, `:downcast:`, `:weary:`, `:tired:`, `:triumph:`, `:rage:`, `:angry:`, `:swear:`, `:devil:`, `:devil_red:`, `:imp:`, `:dead:`, `:melting:`, `:smiling_tear:`, `:sweat_smile:`, `:laughing:`, `:wink:`, `:upside_down:`, `:clouds_face:`, `:clown:`, `:robot:`, `:alien:`, `:ghost:`, `:ghost_sad:`, `:poop:`, `:poop_happy:`, `:monkey:`, `:hear_no_evil:`, `:see_no_evil:`, `:speak_no_evil:`, `:cat_grin:`, `:cat_smile:`, `:cat_joy:`, `:cat_love:`, `:cat_wry:`, `:cat_kiss:`, `:cat_scream:`, `:cat_cry:`, `:cat_angry:`, `:happy:`, `:cool:`, `:cool_gray:`, `:crazy:`, `:evil:`, `:shy:`, `:sleep:`, `:love_struck:`, `:in_love:`, `:crying:`, `:laugh_cry:`, `:mustache:`, `:oh_no:`, `:puke:`, `:smug:`, `:bigeyes:`, `:kissy:`, `:mad:`, `:nervous:`, `:bleh:`, `:terrified:`, `:wow:`, `:toon:`, `:heart_black:`, `:heart_blue:`, `:heart_green:`, `:heart_lightblue:`, `:heart_lilac:`, `:heart_orange:`, `:heart_pink:`, `:heart_purple:`, `:heart_rainbow:`, `:heart_red:`, `:heart_white:`, `:heart_yellow:`, `:love_face:`
- **Shiny hearts:** `:love_red:`, `:love_orange:`, `:love_yellow:`, `:love_lime:`, `:love_green:`, `:love_cyan:`, `:love_blue:`, `:love_purple:`, `:love_magenta:`, `:love_pink:`, `:love_white:`, `:love_black:`, `:love_rainbow:`
- **Dice:** `:dice_1:`, `:dice_2:`, `:dice_3:`, `:dice_4:`, `:dice_5:`, `:dice_6:`
- **Awards & money:** `:gold_medal:`, `:bronze_medal:`, `:coin_bronze:`, `:coin_silver:`, `:coin_gold:`, `:coin_emerald:`, `:coin_purple:`, `:coin_lilac:`, `:silver_medal:`, `:dollar:`, `:dollar_aqua:`, `:dollar_pink:`, `:dollar_red:`, `:money_bag:`, `:cash:`, `:trophy_gold:`, `:trophy_bronze:`, `:trophy_silver:`, `:trophy_purple:`, `:bitcoin:`, `:lucky_cat:`
- **Things:** `:battery_empty:`, `:battery_half:`, `:battery_full:`, `:earth:`, `:jupiter:`, `:basketball:`, `:clock:`, `:lock:`, `:gift_red:`, `:mars:`, `:moon:`, `:sun:`, `:saturn:`, `:venus:`, `:neptune:`, `:uranus:`, `:gift_blue:`, `:gift_green:`, `:gift_yellow:`, `:gift_purple:`, `:gift_pink:`, `:gift_white:`, `:pumpkin:`, `:pumpkin_glow:`, `:skull:`, `:skull_pink:`, `:snowman:`, `:snowman_hat:`, `:soccer:`, `:pokeball:`, `:starcoin:`, `:star_block:`, `:hundred:`, `:hundred_black:`, `:warning:`, `:warning_red:`, `:bomb:`, `:chat:`, `:checkmark:`, `:key:`, `:gear:`, `:yinyang:`, `:rainbow:`, `:galaxy:`, `:night:`, `:crescent:`, `:cloud:`, `:baseball:`, `:greatball:`, `:masterball:`, `:love_pixel:`, `:two_hearts:`, `:rubik:`, `:tennis:`, `:volleyball:`, `:target:`, `:ultraball:`, `:slot_machine:`, `:rose:`, `:snowflake:`, `:spade:`, `:card_diamond:`, `:chrome_star:`
- **Lucky blocks:** `:lucky:`, `:lucky_red:`, `:lucky_orange:`, `:lucky_lime:`, `:lucky_green:`, `:lucky_cyan:`, `:lucky_blue:`, `:lucky_purple:`, `:lucky_magenta:`, `:lucky_pink:`, `:lucky_white:`, `:lucky_black:`
- **Gems:** `:ruby:`, `:amber:`, `:topaz:`, `:peridot:`, `:jade:`, `:aquamarine:`, `:sapphire:`, `:amethyst:`, `:jasper:`, `:onyx:`, `:moonstone:`, `:opal:`, `:citrine:`
- **Logos:** `:facebook:`, `:github:`, `:instagram:`, `:patreon:`, `:paypal:`, `:reddit:`, `:spotify:`, `:steam:`, `:telegram:`, `:tiktok:`, `:twitch_purple:`, `:twitter:`, `:whatsapp:`, `:youtube_red:`, `:bluesky:`, `:netflix:`, `:snapchat:`, `:ethereum:`
- **Candy cubes:** `:pixel:`, `:cane_red:`, `:cane_pink:`, `:cane_purple:`, `:cane_blue:`, `:cane_green:`, `:cane_orange:`, `:cane_yellow:`, `:cane_white:`, `:pastel_blue:`, `:pastel_green:`, `:pastel_orange:`, `:pastel_pink:`, `:pastel_purple:`, `:pastel_yellow:`
- **More flags (ISO codes):** `al`, `ad`, `at`, `by`, `ba`, `bg`, `hr`, `cz`, `dk`, `ee`, `eu`, `fi`, `ge`, `gr`, `hu`, `is`, `ie`, `it`, `xk`, `lv`, `li`, `lt`, `mt`, `md`, `mc`, `me`, `mk`, `no`, `pl`, `pt`, `ro`, `ru`, `sm`, `rs`, `sk`, `si`, `es`, `se`, `ch`, `ua`, `nl`, `be`, `lu`, `england`, `scotland`, `wales`, `va`, `af`, `am`, `az`, `bh`, `bt`, `bn`, `kh`, `cn`, `cy`, `tl`, `hk`, `id`, `ir`, `iq`, `il`, `jo`, `kz`, `kw`, `kg`, `la`, `lb`, `mo`, `my`, `mv`, `mn`, `mm`, `np`, `kp`, `om`, `ph`, `qa`, `sa`, `sg`, `kr`, `lk`, `sy`, `tw`, `tj`, `th`, `tm`, `ae`, `uz`, `vn`, `ye`, `dz`, `ao`, `cm`, `cd`, `eg`, `et`, `gh`, `ci`, `ke`, `ly`, `mg`, `ml`, `ma`, `mz`, `ng`, `rw`, `sn`, `so`, `za`, `sd`, `tz`, `tn`, `ug`, `zm`, `zw`, `ar`, `bs`, `bo`, `cl`, `co`, `cr`, `cu`, `do`, `ec`, `sv`, `gt`, `ht`, `hn`, `jm`, `mx`, `ni`, `pa`, `py`, `pe`, `pr`, `tt`, `uy`, `ve`, `au`, `nz`, `fj`, `gl`
- **Pack animations:** `candy`, `pastel`, `dice_roll`, `lucky_spin`, `love_spin`, `laugh`, `peekaboo`, `battery`, `countdown`

### Built-In Icons (`:icon:` / `icon:<id>`)
- **Country Flags:** `:bd:`, `:in:`, `:pk:`, `:us:`, `:uk:`, `:jp:`, `:de:`, `:fr:`, `:ps:`, `:ca:`, `:br:`, `:tr:`
- **Ranks & HUD:** `:crown:`, `:star:`, `:fire:`, `:heart:`, `:heart_empty:`, `:coin:`, `:diamond:`, `:emerald:`, `:trophy:`, `:globe:`, `:globe2:`, `:globe3:`
- **Social:** `:discord:`, `:youtube:`, `:twitch:`
- **Mobs & Blocks:** `:creeper:`, `:chest:`, `:tnt:`, `:beacon:`
- **Dynamic:** `:me:` (player face), `:flag:` (player's country flag)
- **Vanilla items & HUD:** `:sword:`, `:mace:`, `:trident:`, `:bow:`, `:pickaxe:`, `:chestplate:`, `:totem:`, `:netherstar:`, `:gapple:`, `:elytra:`, `:gold:`, `:xp:`, `:book:`, `:tag:`, `:pearl:`, `:food:`, `:armor:`, `:check:`, `:cross:`, `:info:`, `:search:`, `:link:`, `:news:`, `:mail:`, `:music:`, `:alert:`, `:tv:`
- **Tintable (white):** `:spark:`, `:gem:`, `:dot:`, `:block:`
- **Dynamic:** `:hand:` (held item)
- **Animated:** `globe_spin`, `heart_beat`, `compass_spin`, `clock_spin`, `twinkle`, `sparks`, `soul`, `boom`, `sonic`, `petal`, `signal`

### Built-In Palettes (`$palette`)
`soulfire`, `rainbow`, `gold`, `cyber`, `fire`, `aurora`, `sakura`, `ocean`, `toxic`, `bd`, `ice`, `blood`, `sunset`, `silver`, `hp`, `lava`, `galaxy`, `mint`, `royal`

### Adding Custom Icons, Fonts, Animations & Palettes
In `plugins/PiCore/piglipho.yml`, any `icons:`, `animations:`, or `fonts:` value accepts:
- Vanilla sprite path (`item/diamond`)
- Raw Mojang texture hash (`4595587d745a174cd20f1af5233e46a4249437f39d16e466fd3e3f822867d189`)
- Full `http://textures.minecraft.net/texture/...` URL
- Full Minecraft-Heads Base64 string (`eyJ0ZXh0dXJlcyI6...`)

Run `/piglipho reload` to apply changes without restarting.

---

## 6. Commands & Permissions

| Command | Permission | Description |
|---|---|---|
| `/piglipho demo` | `picore.glipho` *(default: true)* | Watch the effects in your action bar |
| `/piglipho preview <expr>` | `picore.glipho` | Show an expression in chat; click it to copy the placeholder |
| `/piglipho live <expr>` | `picore.glipho` | Play an expression in the action bar for 10 s, with tab completion |
| `/piglipho browse [words] [page]` | `picore.glipho` | Search the vanilla sprites, click to copy |
| `/piglipho emojis` | `picore.glipho` | All emojis, click to copy |
| `/piglipho flag [code\|clear]` | `picore.glipho` | Pick or clear your personal `:flag:` icon |
| `/piglipho icons\|animations\|effects\|fonts\|palettes\|encasers` | `picore.glipho` | See what's available |
| `/piglipho reload` | `picore.admin` *(default: op)* | Hot-reload `plugins/PiCore/piglipho.yml` |

- `preview` and `live` only accept `{player_name}` from players without `picore.admin`, because other placeholders can expose server data.
- `/piglipho flag` accepts country flags only. Allow more with `settings.extra-flags: [creeper, globe]`.

Per-flag permission fallback (if a player hasn't used `/piglipho flag`): `piglipho.flag.<code>` (e.g. `piglipho.flag.bd`).

---

## 7. Java API (for PiCore Ecosystem Plugins)

Every plugin depending on `PiCore` (`PixelProfiler`, `PixelUtilities`, `MorphicGames`, `PixelKOTH`, etc.) gets both the `PiGlipho` facade and native `<head_texture:...>` rendering inside `PiText.component(...)`:

```java
// Render to MiniMessage string (for TAB, PAPI, configs)
String mm = PiGlipho.render(player, "#ffffff:#bbbbbb_:bd:Pixeledge");

// Render directly to an Adventure Component (for chat, actionbar, titles, menus, holograms)
Component comp = PiGlipho.component(player, "~wave_$soulfire_:flag:{player_name}");

// Non-text icons, tinted raw heads, and encasers
String flag = PiGlipho.icon("bd");
String goldStar = PiGlipho.head("9169e85a8a4fca5c595a9d293f5ddf1068dc6db99f0700dd4d5b673865501a67", "#FFD200");
String badge = PiGlipho.encase(player, "vip_wrap", player.getName());

String sword = PiGlipho.sprite("item/diamond_sword", null);     // any vanilla sprite, optional tint
String held = PiGlipho.item(player.getInventory().getItemInMainHand().getType());

// Direct PiText MiniMessage tags also work anywhere:
Component direct = PiText.component("<#35E0D0><head_texture:4595587d745a174cd20f1af5233e46a4249437f39d16e466fd3e3f822867d189> SoulsCraft");
```


---

## 8. Decorative & Candy Bar Texture Reference

All hashes below are verified Mojang CDN textures (`https://textures.minecraft.net/texture/<HASH>`). Use them directly in TAB (`<head_texture:HASH>`), in `%piglipho_head:HASH%`, or register them under `icons:` in `plugins/PiCore/piglipho.yml`.

### 8.1 Candy Cane Cubes (Diagonal Striped — 8 Colors)

Great for seamless barber-pole / chasing-stripe bars when placed side-by-side with no spaces.

| Color | Mojang Texture Hash | MiniMessage Tag |
| --- | --- | --- |
| **Red** | `2b21617d2755bc20f8f7e388f49e48582745fec16bb14c776f7118f98c55e8` | `<head_texture:2b21617d2755bc20f8f7e388f49e48582745fec16bb14c776f7118f98c55e8>` |
| **Pink** | `17752bdccad6a4678b6eaa5923738aa63d0b7517180329216f0aa34feb55eb` | `<head_texture:17752bdccad6a4678b6eaa5923738aa63d0b7517180329216f0aa34feb55eb>` |
| **Purple** | `d1081830e644d29ee194bd65e74099fb9747da8c3d8817f94829e65cfce49a` | `<head_texture:d1081830e644d29ee194bd65e74099fb9747da8c3d8817f94829e65cfce49a>` |
| **Blue** | `2542575423246faa73a3763e1b46dcfa3f46edb9b15acb0bc1190146ee19d` | `<head_texture:2542575423246faa73a3763e1b46dcfa3f46edb9b15acb0bc1190146ee19d>` |
| **Green** | `7ecd5e8480214bd633756e6192e1473ce26aaba7a6fb82f591880ab4877563` | `<head_texture:7ecd5e8480214bd633756e6192e1473ce26aaba7a6fb82f591880ab4877563>` |
| **Orange** | `85331cfc6cbc9d4697fd35bb84d58da4099bad927e9fa66e896dc5275cd379` | `<head_texture:85331cfc6cbc9d4697fd35bb84d58da4099bad927e9fa66e896dc5275cd379>` |
| **Yellow** | `9361a7847b8c1d08de0438d58a5a32475d61728a3d651498fe867bd5d598` | `<head_texture:9361a7847b8c1d08de0438d58a5a32475d61728a3d651498fe867bd5d598>` |
| **White** | `4e52adb8bd3ce7f890ec1c2a007f52892811af01e2537af013a1f7d6d20b4f86` | `<head_texture:4e52adb8bd3ce7f890ec1c2a007f52892811af01e2537af013a1f7d6d20b4f86>` |

### 8.2 Valentines Candy Pastel Cubes (Glossy Pastel — 6 Colors)

Clean soft-pastel translucent cubes — great for checker bars, pastel dividers, progress bars, and cute UI borders.

| Color | Mojang Texture Hash | MiniMessage Tag |
| --- | --- | --- |
| **Blue** | `b53b445e633e8bd91693dd0eaebdafc95fb642afd0fd8ca8347797c5c68c0cbe` | `<head_texture:b53b445e633e8bd91693dd0eaebdafc95fb642afd0fd8ca8347797c5c68c0cbe>` |
| **Green (Mint)** | `84865e4753564036b0555dd13516952299354be67736466edafd72f3b1cb9d10` | `<head_texture:84865e4753564036b0555dd13516952299354be67736466edafd72f3b1cb9d10>` |
| **Orange (Peach)** | `334ec0c4d52ed1826b198247e7b95469916320d36d1f2727f482b75c4be9bd92` | `<head_texture:334ec0c4d52ed1826b198247e7b95469916320d36d1f2727f482b75c4be9bd92>` |
| **Pink** | `d084f68029f6c381025ddb206b39dc36f460467a41348855bbe8599123a1901b` | `<head_texture:d084f68029f6c381025ddb206b39dc36f460467a41348855bbe8599123a1901b>` |
| **Purple (Lavender)** | `c156cfcfbc9eff50eb24a3d4445c65d67e46ab051f427942eb62bf2da27333c` | `<head_texture:c156cfcfbc9eff50eb24a3d4445c65d67e46ab051f427942eb62bf2da27333c>` |
| **Yellow** | `9e5f71a0d924928f03ec3bebd72b1c4e54425f780519116d7ca8294823014dba` | `<head_texture:9e5f71a0d924928f03ec3bebd72b1c4e54425f780519116d7ca8294823014dba>` |

### 8.3 Universal Tintable Solid Pixel Cube (for Multiline Pixel Art & Flags)

One single verified white cube (`white_concrete`) that tints cleanly to **any** `<#HEX>` color (zero extra textures to download/cache):

| Block | Mojang Texture Hash | Example Usage |
| --- | --- | --- |
| **White Concrete** | `2dca60e4e23c627979abb26f28bb9183ae8c2c6febe54b3c89b8fc463f3a4005` | `<#006A4E><head_texture:2dca60e4e23c627979abb26f28bb9183ae8c2c6febe54b3c89b8fc463f3a4005>` |

Built in as `:pixel:`, so `:pixel#006A4E:` gives the same green block.

### 8.4 Recipes

The cubes above are built in as `cane_<color>`, `pastel_<color>` and `pixel`, nothing to register:

- `%piglipho_line:16:cane_red,cane_white:200%` for a running barber pole
- `%piglipho_bar:{player_health}:20:pastel_pink:pastel_blue:10%` for a pastel health bar
- `%piglipho_anim:candy%` for a cube that changes colour

> [!TIP]
> **Performance Tip for TAB Animations:** Always keep head textures untinted (`<white>`) and use only verified HTTP 200 Mojang hashes at `change-interval: 200–350` (2–8 frames). Unverified/404 hashes or rapid per-frame tint changes can stall the Minecraft client's skin loader.
