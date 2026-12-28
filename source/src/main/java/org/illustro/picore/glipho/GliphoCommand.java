package org.illustro.picore.glipho;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.illustro.picore.utils.PiText;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * {@code /piglipho}: preview expressions (chat, or animated in the action bar), browse and copy sprites,
 * pick a personal flag, and reload the config.
 */
public final class GliphoCommand implements TabExecutor {

    private static final Pattern OWN_NAME = Pattern.compile("\\{player(_name)?\\}", Pattern.CASE_INSENSITIVE);
    private static final int PAGE_SIZE = 40;
    private static final int LIVE_TICKS = 200;
    private static final List<String> SUBS = List.of("preview", "live", "demo", "browse", "flag", "emojis", "icons", "animations",
            "effects", "fonts", "palettes", "encasers", "reload");

    /** Shown one after the other by /piglipho demo. */
    private static final List<String> DEMO = List.of(
            "~wave_$soulfire_:me:{player_name}",
            "~comet:80_$galaxy_+glow_:netherstar:COMET",
            "~flame:80_$lava_:fire:FLAME:lava:",
            "~decode:80_$cyber_DECODING",
            "~sparkle_$royal_@rune_enchanted",
            "~scan:80_$ice_+sc_:gem*:packless sprites:gem*:",
            ":joy::heart_eyes::sunglasses::party::skull:", "line:16:cane_red,cane_white:200", "line:12:pastel_blue,pastel_green,pastel_orange,pastel_pink,pastel_purple,pastel_yellow:200",
            "anim:countdown", "hearts:13:20", "meter:7:10:12:$hp", "~rainbow_:item/diamond_sword:LOOT:totem:");

    private final Plugin plugin;
    private final GliphoRegistry registry;
    private final GliphoRenderer renderer;
    private final Map<UUID, BukkitTask> live = new ConcurrentHashMap<>();

    public GliphoCommand(Plugin plugin, GliphoRegistry registry, GliphoRenderer renderer) {
        this.plugin = plugin;
        this.registry = registry;
        this.renderer = renderer;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String label, @NotNull String[] args) {
        Player p = sender instanceof Player pl ? pl : null;
        String rest = args.length > 1 ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)) : "";
        switch (args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT)) {
            case "preview", "test" -> {
                if (!checkExpr(sender, "preview", rest)) return true;
                sender.sendMessage(title("PiGlipho").append(PiText.component(renderer.render(p, rest)))
                        .hoverEvent(HoverEvent.showText(PiText.component("<#94A3B8>Click to copy the placeholder")))
                        .clickEvent(ClickEvent.copyToClipboard("%piglipho_" + rest + "%")));
            }
            case "live" -> {
                if (p == null) return tell(sender, "<#F43F5E>Players only.");
                if (!checkExpr(sender, "live", rest)) return true;
                play(p, List.of(rest));
            }
            case "demo" -> {
                if (p == null) return tell(sender, "<#F43F5E>Players only.");
                play(p, DEMO);
            }
            case "browse", "search", "sprites" -> browse(sender, args);
            case "flag" -> flag(sender, p, args);
            case "emojis", "emoji" -> gallery(sender, "Emojis", registry.iconGroups().getOrDefault("emoji", Set.of()));
            case "icons" -> icons(sender, rest.toLowerCase(Locale.ROOT));
            case "animations", "anims" -> gallery(sender, "Animations", registry.animationNames());
            case "effects" -> tell(sender, "<#35E0D0><b>Effects</b> <#EEF6FF>~" + String.join("  ~", GliphoRenderer.MODES)
                    + "\n<#94A3B8>See one move: <#35E0D0>/piglipho live ~comet_$galaxy_+glow_HELLO");
            case "fonts" -> samples(sender, "Fonts", registry.fontNames(), f -> "@" + f + "_Abc 123");
            case "palettes" -> samples(sender, "Palettes", registry.paletteNames(), c -> "meter:1:1:10:$" + c);
            case "encasers" -> tell(sender, "<#35E0D0><b>Encasers</b> <#EEF6FF>" + String.join(", ", registry.encaserNames()));
            case "reload" -> {
                if (!sender.hasPermission("picore.admin")) return tell(sender, "<#F43F5E>No permission.");
                registry.reload();
                tell(sender, "<#34D399>✔ Reloaded piglipho.yml (" + registry.iconNames().size() + " icons, "
                        + registry.fontNames().size() + " fonts, " + registry.encaserNames().size() + " encasers).");
            }
            default -> help(sender);
        }
        return true;
    }

    /** Placeholders can expose server data, so only admins may put arbitrary ones into a preview. */
    private boolean checkExpr(CommandSender sender, String sub, String expr) {
        if (expr.isBlank()) return !tell(sender, "<#94A3B8>Usage: <#35E0D0>/piglipho " + sub + " \\<expr>");
        if (!sender.hasPermission("picore.admin") && OWN_NAME.matcher(expr).replaceAll("").indexOf('{') >= 0) {
            return !tell(sender, "<#F43F5E>✖ You can only use {player_name} here.");
        }
        return true;
    }

    /** Runs expressions in the action bar, ten seconds for one or three seconds each for several. */
    private void play(Player p, List<String> exprs) {
        UUID id = p.getUniqueId();
        BukkitTask old = live.remove(id);
        if (old != null) old.cancel();
        int each = exprs.size() == 1 ? LIVE_TICKS : 60;
        int[] tick = {0};
        live.put(id, Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            int page = tick[0] / each;
            if (!p.isOnline() || page >= exprs.size()) {
                BukkitTask self = live.remove(id);
                if (self != null) self.cancel();
                if (p.isOnline()) p.sendActionBar(Component.empty());
                return;
            }
            p.sendActionBar(PiText.component(renderer.render(p, exprs.get(page))));
            tick[0] += 2;
        }, 0L, 2L));
    }

    private void browse(CommandSender sender, String[] args) {
        int page = 1, end = args.length;
        if (end > 2 && args[end - 1].matches("\\d{1,3}")) page = Integer.parseInt(args[--end]);
        String query = end > 1 ? String.join(" ", Arrays.copyOfRange(args, 1, end)).toLowerCase(Locale.ROOT) : "item/";
        List<String> hits = registry.search(query);
        hits.addAll(GliphoSprites.search(query));
        int pages = Math.max(1, (hits.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        page = Math.max(1, Math.min(pages, page));
        Component out = title(hits.size() + " sprites").append(Component.text(query));
        for (int i = (page - 1) * PAGE_SIZE, n = 0; i < Math.min(hits.size(), page * PAGE_SIZE); i++, n++) {
            out = out.append(n % 20 == 0 ? Component.newline() : Component.space()).append(copyable(hits.get(i)));
        }
        if (pages > 1) {
            out = out.append(Component.newline())
                    .append(pageButton("« ", query, page - 1, pages))
                    .append(PiText.component("<#94A3B8>" + page + "/" + pages))
                    .append(pageButton(" »", query, page + 1, pages));
        }
        sender.sendMessage(out);
    }

    private static Component pageButton(String label, String query, int page, int pages) {
        if (page < 1 || page > pages) return PiText.component("<#334155>" + label);
        return PiText.component("<#35E0D0>" + label).clickEvent(ClickEvent.runCommand("/piglipho browse " + query + " " + page));
    }

    /** The head pack is too big for one message, so without a group this only lists what there is. */
    private void icons(CommandSender sender, String group) {
        Map<String, Set<String>> groups = registry.iconGroups();
        Set<String> inPack = new HashSet<>(registry.flagCodes());
        groups.values().forEach(inPack::addAll);
        List<String> basics = registry.iconNames().stream().filter(n -> !inPack.contains(n)).toList();
        if (groups.containsKey(group)) {
            gallery(sender, group, groups.get(group));
            return;
        }
        gallery(sender, "Basic icons", basics);
        Component out = PiText.component("<#94A3B8>More:");
        for (Map.Entry<String, Set<String>> g : groups.entrySet()) {
            out = out.append(PiText.component(" <#35E0D0>[" + g.getKey() + " " + g.getValue().size() + "]")
                    .clickEvent(ClickEvent.runCommand("/piglipho icons " + g.getKey())));
        }
        sender.sendMessage(out);
    }

    private void gallery(CommandSender sender, String name, Collection<String> ids) {
        Component out = title(name + " (" + ids.size() + ")").append(PiText.component("<#94A3B8>hover for the name, click to copy"));
        int n = 0;
        for (String id : ids) {
            out = out.append(n++ % 20 == 0 ? Component.newline() : Component.space()).append(copyable(id));
        }
        sender.sendMessage(out);
    }

    private Component copyable(String id) {
        return PiText.component(renderer.render(null, "icon:" + id))
                .hoverEvent(HoverEvent.showText(PiText.component("<#EEF6FF>:" + id + ":\n<#94A3B8>Click to copy")))
                .clickEvent(ClickEvent.copyToClipboard(":" + id + ":"));
    }

    private void samples(CommandSender sender, String name, Collection<String> ids, Function<String, String> expr) {
        Component out = title(name + " (" + ids.size() + ")");
        for (String id : ids) {
            out = out.append(Component.newline()).append(PiText.component(renderer.render(null, expr.apply(id)) + " <#94A3B8>" + id));
        }
        sender.sendMessage(out);
    }

    private void flag(CommandSender sender, Player p, String[] args) {
        if (p == null) {
            tell(sender, "<#F43F5E>Players only.");
            return;
        }
        if (args.length < 2) {
            Component out = title("Flags").append(PiText.component("<#94A3B8>click one to wear it"));
            int n = 0;
            for (String code : registry.flagCodes()) {
                out = out.append(n++ % 12 == 0 ? Component.newline() : Component.space())
                        .append(PiText.component(renderer.render(p, "icon:" + code) + " <#EEF6FF>" + code)
                                .clickEvent(ClickEvent.runCommand("/piglipho flag " + code)));
            }
            sender.sendMessage(out);
            return;
        }
        String code = args[1].toLowerCase(Locale.ROOT);
        if (code.equals("clear") || code.equals("none")) {
            registry.setPlayerFlag(p.getUniqueId(), null);
            tell(sender, "<#34D399>✔ Cleared your flag.");
        } else if (!registry.flagCodes().contains(code) || registry.icon(code) == null) {
            // Not every icon: a crown or a YouTube logo here would pass as a rank badge.
            tell(sender, "<#F43F5E>✖ Unknown flag. See <#FFFFFF>/piglipho flag");
        } else {
            registry.setPlayerFlag(p.getUniqueId(), code);
            tell(sender, "<#34D399>✔ Flag set to " + renderer.render(p, "icon:" + code) + " <#FFFFFF>" + code);
        }
    }

    private static Component title(String name) {
        return PiText.component("<#4B6580>« <#35E0D0><b>" + name + "</b> <#4B6580>» ");
    }

    private static boolean tell(CommandSender s, String text) {
        s.sendMessage(PiText.component(text));
        return true;
    }

    private void help(CommandSender s) {
        s.sendMessage(title("PiGlipho").append(PiText.component("<#94A3B8>packless sprites, effects and encasers")));
        tell(s, " <#35E0D0>/piglipho demo <#64748B>- watch the effects in your action bar");
        tell(s, " <#35E0D0>/piglipho preview|live \\<expr> <#64748B>- try an expression in chat, or moving in the action bar");
        tell(s, " <#35E0D0>/piglipho browse [words] <#64748B>- search " + GliphoSprites.count() + " vanilla sprites");
        tell(s, " <#35E0D0>/piglipho flag [code] <#64748B>- pick your :flag: icon");
        tell(s, " <#35E0D0>/piglipho emojis <#64748B>- all emojis, click to copy");
        tell(s, " <#35E0D0>/piglipho icons|animations|effects|fonts|palettes|encasers <#64748B>- see what's built in");
        if (s.hasPermission("picore.admin")) tell(s, " <#35E0D0>/piglipho reload <#64748B>- reload piglipho.yml");
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command cmd, @NotNull String alias, @NotNull String[] args) {
        List<String> out = new ArrayList<>();
        String last = args[args.length - 1].toLowerCase(Locale.ROOT);
        if (args.length == 1) {
            for (String s : SUBS) if (s.startsWith(last)) out.add(s);
        } else if (args.length == 2) {
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "flag" -> {
                    for (String code : registry.flagCodes()) if (code.startsWith(last)) out.add(code);
                    if ("clear".startsWith(last)) out.add("clear");
                }
                case "browse" -> {
                    registry.search(last).stream().limit(40).forEach(out::add);
                    GliphoSprites.search(last).stream().limit(40).forEach(out::add);
                }
                case "icons" -> {
                    for (String g : registry.iconGroups().keySet()) if (g.startsWith(last)) out.add(g);
                }
                case "preview", "live" -> suggestExpr(args[1], out);
                default -> { }
            }
        }
        return out;
    }

    /** Completes the option being typed: ~effect, $palette, @font or +style. */
    private void suggestExpr(String typed, List<String> out) {
        int start = typed.lastIndexOf('_') + 1;
        String head = typed.substring(0, start), part = typed.substring(start).toLowerCase(Locale.ROOT);
        List<String> options = new ArrayList<>();
        GliphoRenderer.MODES.forEach(m -> options.add("~" + m));
        registry.paletteNames().forEach(c -> options.add("$" + c));
        registry.fontNames().forEach(f -> options.add("@" + f));
        for (String m : List.of("glow", "sc", "gap", "bold", "noshadow", "compact", "brackets", "chevrons", "w12")) options.add("+" + m);
        for (String o : options) if (o.startsWith(part)) out.add(head + o + "_");
    }
}
