package org.illustro.picore.utils;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.object.ObjectContents;
import net.kyori.adventure.text.object.PlayerHeadObjectContents;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * MiniMessage tags backed by Adventure object components (Minecraft 1.21.9+).
 * <p>Kept apart from {@link PiText} on purpose: older servers ship an Adventure without
 * {@code ObjectContents}, and merely verifying a class that uses it throws there.
 * Only load this class after checking that {@code ObjectContents} exists.
 */
final class ObjectTags {

    private ObjectTags() {}

    static TagResolver resolver() {
        return TagResolver.resolver(
                TagResolver.resolver("head_texture", (args, ctx) -> {
                    String hash = args.popOr("head_texture requires a Mojang texture hash").value().trim();
                    String json = "{\"textures\":{\"SKIN\":{\"url\":\"http://textures.minecraft.net/texture/" + hash + "\"}}}";
                    return head(Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)));
                }),
                TagResolver.resolver("head_b64", (args, ctx) ->
                        head(args.popOr("head_b64 requires a base64 texture value").value().trim())));
    }

    private static Tag head(String b64) {
        return Tag.selfClosingInserting(Component.object(ObjectContents.playerHead()
                .profileProperty(PlayerHeadObjectContents.property("textures", b64))
                .hat(true)
                .build()));
    }
}
