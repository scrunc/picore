package org.illustro.picore.model;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.profile.PlayerProfile;
import org.bukkit.profile.PlayerTextures;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Builds a player-head {@link ItemStack} from a base64 texture, URL, or player name. */
public final class Heads {

    private static final Pattern URL_IN_JSON = Pattern.compile("\"url\"\\s*:\\s*\"([^\"]+)\"");

    private Heads() {}

    public static ItemStack create(String value) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        if (value == null || value.isEmpty()) return head;
        SkullMeta meta = (SkullMeta) head.getItemMeta();
        try {
            if (value.startsWith("http")) {
                applyUrl(meta, value);
            } else if (looksBase64(value)) {
                String json = new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
                Matcher m = URL_IN_JSON.matcher(json);
                if (m.find()) applyUrl(meta, m.group(1));
            } else {
                org.bukkit.entity.Player online = Bukkit.getPlayerExact(value);
                if (online != null) {
                    org.illustro.picore.menu.PiSkull.apply(meta, online.getUniqueId(), online.getName());
                }
            }
        } catch (Exception ignored) {
        }
        head.setItemMeta(meta);
        return head;
    }

    private static void applyUrl(SkullMeta meta, String url) throws Exception {
        PlayerProfile profile = Bukkit.createPlayerProfile(
                UUID.nameUUIDFromBytes(("picore-head:" + url).getBytes(StandardCharsets.UTF_8)));
        PlayerTextures tex = profile.getTextures();
        tex.setSkin(URI.create(url).toURL());
        profile.setTextures(tex);
        meta.setOwnerProfile(profile);
    }

    private static boolean looksBase64(String s) {
        return s.length() >= 40 && s.matches("[A-Za-z0-9+/=]+");
    }
}
