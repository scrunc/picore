package org.illustro.picore.dialog;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.function.Consumer;

/**
 * Immutable specification for a rendered custom dialog screen.
 */
public record PiDialogView(
        Component title,
        PiDialogCanvas canvas,
        PiDialogActions actions,
        List<FooterButton> footer,
        int columns
) {
    public record FooterButton(Component label, int width, Consumer<Player> handler, String url) {
        public static FooterButton action(Component label, int width, Consumer<Player> handler) {
            return new FooterButton(label, width, handler, null);
        }

        public static FooterButton close(Component label, int width) {
            return new FooterButton(label, width, null, null);
        }

        public static FooterButton link(Component label, int width, String url) {
            return new FooterButton(label, width, null, url);
        }
    }
}
