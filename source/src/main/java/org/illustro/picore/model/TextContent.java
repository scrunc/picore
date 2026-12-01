package org.illustro.picore.model;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.function.BiFunction;

/**
 * A {@code text_display} payload — MiniMessage text + line width, background, opacity, flags,
 * and optional per-viewer placeholder resolution.
 */
public final class TextContent implements DisplayContent {

    private static final int META_TEXT = 23;
    private static final int META_LINE_WIDTH = 24;
    private static final int META_BACKGROUND = 25;
    private static final int META_OPACITY = 26;
    private static final int META_FLAGS = 27;

    private static volatile BiFunction<Player, String, String> placeholderResolver;

    public static void setPlaceholderResolver(BiFunction<Player, String, String> resolver) {
        placeholderResolver = resolver;
    }

    private final String template;
    private final String current;
    private final Component text;
    private final int lineWidth;
    private final int background;
    private final byte opacity;
    private final byte flags;

    public TextContent(String miniMessage, int lineWidth, int background, int opacity, byte flags) {
        this.template = miniMessage == null ? "" : miniMessage;
        this.current = this.template;
        this.text = MiniMessage.miniMessage().deserialize(toMiniMessage(this.template));
        this.lineWidth = lineWidth;
        this.background = background;
        this.opacity = (byte) opacity;
        this.flags = flags;
    }

    private TextContent(Component component, int lineWidth, int background, int opacity, byte flags) {
        this.template = "";
        this.current = "";
        this.text = component == null ? Component.empty() : component;
        this.lineWidth = lineWidth;
        this.background = background;
        this.opacity = (byte) opacity;
        this.flags = flags;
    }

    public static TextContent ofComponent(Component component, int lineWidth, int background, int opacity, byte flags) {
        return new TextContent(component, lineWidth, background, opacity, flags);
    }

    private TextContent(String resolved, int lineWidth, int background, byte opacity, byte flags, String template) {
        this.template = template;
        this.current = resolved == null ? "" : resolved;
        this.text = MiniMessage.miniMessage().deserialize(toMiniMessage(this.current));
        this.lineWidth = lineWidth;
        this.background = background;
        this.opacity = opacity;
        this.flags = flags;
    }

    public String template() { return template; }
    public String current() { return current; }
    public boolean isLive() { return template.indexOf('%') >= 0 && template.indexOf('%') != template.lastIndexOf('%'); }

    public TextContent withLayout(int newLineWidth, String align) {
        byte f = (byte) (flags & ~0x18);
        if ("left".equalsIgnoreCase(align)) f |= 0x08;
        else if ("right".equalsIgnoreCase(align)) f |= 0x10;
        return new TextContent(current, newLineWidth, background, opacity, f, template);
    }

    public int lineWidth() { return lineWidth; }
    public String align() { return (flags & 0x08) != 0 ? "left" : (flags & 0x10) != 0 ? "right" : "center"; }

    public TextContent withText(String resolved) {
        return new TextContent(resolved, lineWidth, background, opacity, flags, template);
    }

    public TextContent withText(String resolved, String newTemplate) {
        return new TextContent(resolved, lineWidth, background, opacity, flags, newTemplate != null ? newTemplate : template);
    }

    @Override public boolean centerAnchored() { return true; }
    @Override public EntityType entityType() { return EntityTypes.TEXT_DISPLAY; }

    @Override
    public void appendMeta(List<EntityData<?>> data) {
        appendMeta(data, null);
    }

    @Override
    public void appendMeta(List<EntityData<?>> data, Player viewer) {
        Component toRender = this.text;
        if (viewer != null && isLive()) {
            String resolved = resolvePlaceholders(viewer, template);
            if (resolved != null && !resolved.isEmpty()) {
                toRender = MiniMessage.miniMessage().deserialize(toMiniMessage(resolved));
            }
        }
        data.add(new EntityData<>(META_TEXT, EntityDataTypes.ADV_COMPONENT, toRender));
        data.add(new EntityData<>(META_LINE_WIDTH, EntityDataTypes.INT, lineWidth));
        data.add(new EntityData<>(META_BACKGROUND, EntityDataTypes.INT, background));
        data.add(new EntityData<>(META_OPACITY, EntityDataTypes.BYTE, opacity));
        data.add(new EntityData<>(META_FLAGS, EntityDataTypes.BYTE, flags));
    }

    private static String resolvePlaceholders(Player viewer, String input) {
        BiFunction<Player, String, String> custom = placeholderResolver;
        if (custom != null) {
            try { return custom.apply(viewer, input); } catch (Throwable ignored) {}
        }
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try { return me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(viewer, input); } catch (Throwable ignored) {}
        }
        return input;
    }

    /** Convert legacy Minecraft &amp; / &amp;#RRGGBB codes to MiniMessage tags while preserving existing MiniMessage tags. */
    public static String toMiniMessage(String s) {
        if (s == null || (s.indexOf('&') < 0 && s.indexOf('\u00A7') < 0)) return s == null ? "" : s;
        StringBuilder out = new StringBuilder(s.length() + 16);
        int len = s.length();
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if ((c == '&' || c == '\u00A7') && i + 1 < len) {
                char code = Character.toLowerCase(s.charAt(i + 1));
                if (code == '#' && i + 7 < len) {
                    String hex = s.substring(i + 2, i + 8);
                    if (hex.matches("[0-9a-fA-F]{6}")) {
                        out.append("<#").append(hex).append('>');
                        i += 7;
                        continue;
                    }
                }
                String tag = switch (code) {
                    case '0' -> "<black>";
                    case '1' -> "<dark_blue>";
                    case '2' -> "<dark_green>";
                    case '3' -> "<dark_aqua>";
                    case '4' -> "<dark_red>";
                    case '5' -> "<dark_purple>";
                    case '6' -> "<gold>";
                    case '7' -> "<gray>";
                    case '8' -> "<dark_gray>";
                    case '9' -> "<blue>";
                    case 'a' -> "<green>";
                    case 'b' -> "<aqua>";
                    case 'c' -> "<red>";
                    case 'd' -> "<light_purple>";
                    case 'e' -> "<yellow>";
                    case 'f' -> "<white>";
                    case 'k' -> "<obfuscated>";
                    case 'l' -> "<bold>";
                    case 'm' -> "<strikethrough>";
                    case 'n' -> "<underlined>";
                    case 'o' -> "<italic>";
                    case 'r' -> "<reset>";
                    default -> null;
                };
                if (tag != null) {
                    out.append(tag);
                    i++;
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString();
    }
}
