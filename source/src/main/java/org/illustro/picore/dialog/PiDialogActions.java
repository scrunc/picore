package org.illustro.picore.dialog;

import net.kyori.adventure.nbt.api.BinaryTagHolder;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Per-render click token registry for {@link PiDialogCanvas} and dialog footer buttons.
 */
public final class PiDialogActions {

    private final long session;
    private final Map<String, Consumer<Player>> handlers = new ConcurrentHashMap<>();
    private final Set<String> silent = ConcurrentHashMap.newKeySet();

    PiDialogActions(long session) {
        this.session = session;
    }

    public ClickEvent on(Consumer<Player> handler) {
        return ClickEvent.custom(PiDialogs.CLICK_KEY, payload(handler, true));
    }

    public ClickEvent onSilent(Consumer<Player> handler) {
        return ClickEvent.custom(PiDialogs.CLICK_KEY, payload(handler, false));
    }

    public BinaryTagHolder payload(Consumer<Player> handler, boolean sound) {
        String token = session + ":" + handlers.size();
        handlers.put(token, handler);
        if (!sound) silent.add(token);
        return BinaryTagHolder.binaryTagHolder("{t:\"" + token + "\"}");
    }

    Consumer<Player> handler(String token) {
        return handlers.get(token);
    }

    boolean hasSound(String token) {
        return !silent.contains(token);
    }
}
