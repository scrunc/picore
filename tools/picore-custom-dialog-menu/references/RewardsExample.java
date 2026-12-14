import arcade.RewardMenu;
import java.util.*;
import java.util.function.BiConsumer;
import org.bukkit.entity.Player;
import org.illustro.picore.dialog.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEventSource;

/** Call on the player thread after pack readiness. Bind preview to your own read-only detail view. */
public final class RewardsExample {
    public static void show(PiDialogs dialogs, PiGlyphPack pack, Player player,
            Map<String,String> labels, BiConsumer<Player,String> preview) {
        PiDialogActions actions = dialogs.actions();
        Map<String,ClickEvent> clicks = new HashMap<>();
        Map<String,HoverEventSource<?>> tips = new HashMap<>();
        for (String id : List.of("daily","weekly","season")) {
            clicks.put(id, actions.on(p -> preview.accept(p,id)));
            tips.put(id, Component.text("Preview "+id+" rewards"));
        }
        var canvas=RewardMenu.draw(pack,labels,Map.of(),clicks,tips,false);
        dialogs.show(player,new PiDialogView(Component.text("Rewards"),canvas,actions,
            List.of(PiDialogView.FooterButton.close(Component.text("Close"),80)),1));
    }
}
