package org.illustro.picore.vault;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * PiVault (PiCore 1.11, ADR 0140) - moved here from Morphic Games' InventoryVault so every game plugin (Morphic
 * Games, PiTrials, ...) shares ONE audited implementation. Create one per plugin:
 * {@code new PiVault(plugin, uuid -> inGame(uuid))}, register it as a listener, then {@link #stash} before a game and
 * {@link #restore} after. Stashes live in {@code plugins/<owner>/stash/}; items are tagged {@code <owner>:game_item}.
 *
 * <p>Keeps a player's real belongings safe while they play. Invariant: <b>real items live in exactly one
 * place at all times — the live inventory or the stash file — and game items never exist outside a match.</b>
 * Built from the ArcadeGames teardown (docs/arcadegames-inventory-safety-analysis.md, holes H1–H7):
 *
 * <ul>
 *   <li><b>Stash before wipe</b> — close the inventory (cursor + 2×2 grid return to it), write all 41 slots
 *       to {@code stash/<uuid>.dat} (temp file → fsync → atomic rename), set the {@code in_match} PDC flag,
 *       THEN wipe. A crash at any point leaves either the untouched inventory or a complete stash.</li>
 *   <li><b>Crash recovery</b> on join: flag + stash = restore; stash without flag = the player file was never
 *       saved mid-match, so it already holds the real items and the stash is parked as {@code .orphan}.</li>
 *   <li><b>Merge on restore</b> — anything in the match inventory WITHOUT the game-item tag came from outside
 *       (votes, crates, mail) and is added back on top; tagged items are discarded.</li>
 *   <li><b>Restore → saveData → retire stash</b>, in that order, so the player file is authoritative before
 *       the stash disappears. Retired stashes are kept as {@code <uuid>.last} (never deleted).</li>
 *   <li><b>Never re-stash</b> over a live stash; the ender chest is never captured; a sweeper strips game
 *       items from anyone not in a match.</li>
 * </ul>
 */
public final class PiVault implements Listener {

    private static final String MAGIC = "MGSTASH";       // kept: Morphic Games stashes stay readable after it switches over
    private static final int FORMAT = 2;

    private final Plugin plugin;
    private final File dir;
    private final NamespacedKey itemKey;
    private final List<NamespacedKey> extraKeys = new ArrayList<>();   // other PDC keys that mark this plugin's items
    private final NamespacedKey flagKey;
    private final Predicate<UUID> inMatch;
    private final Map<UUID, StashedState> cache = new HashMap<>();
    private final Set<UUID> onDisk = new HashSet<>();
    private final Set<UUID> restoring = new HashSet<>();
    private Predicate<World> gameWorld = w -> false;       // the plugin's own (void / instance) worlds: never a place to send someone "home"
    private final Map<UUID, List<ItemStack>> pending = new HashMap<>();   // restore waiting for the trip home (+ extras)

    /** Items carrying {@code key} (any type) also count as game items (control items, menu icons ...). */
    public PiVault alsoTag(NamespacedKey key) {
        if (key != null) extraKeys.add(key);
        return this;
    }

    public PiVault(Plugin plugin, Predicate<UUID> inMatch) {
        this.plugin = plugin;
        this.dir = new File(plugin.getDataFolder(), "stash");
        this.itemKey = new NamespacedKey(plugin, "game_item");
        this.flagKey = new NamespacedKey(plugin, "in_match");
        this.inMatch = inMatch;
        dir.mkdirs();
        File[] files = dir.listFiles((d, n) -> n.endsWith(".dat"));
        if (files != null) for (File f : files) {
            try { onDisk.add(UUID.fromString(f.getName().substring(0, f.getName().length() - 4))); }
            catch (IllegalArgumentException ignored) { }
        }
    }

    /** Which worlds are the plugin's own (arena / instance / lobby / hall). */
    public void setGameWorlds(Predicate<World> test) { this.gameWorld = test == null ? w -> false : test; }

    /**
     * Where a player goes home to. Normally the spot they left from - but someone who queued while standing INSIDE a
     * game world (teleported into an arena to look, /tp to a watcher...) would be sent back into the void; they go to
     * the main world's spawn instead.
     */
    public Location home(Location saved) {
        if (saved != null && saved.getWorld() != null && !gameWorld.test(saved.getWorld())) return saved;
        for (World w : Bukkit.getWorlds()) if (!gameWorld.test(w)) return w.getSpawnLocation().add(0.5, 0, 0.5);
        return saved;
    }

    private java.util.function.Consumer<Player> beforeTravel = p -> { };

    /** Runs right before every trip home (clears combat tags that would make the teleport be refused). */
    public void setBeforeTravel(java.util.function.Consumer<Player> hook) { this.beforeTravel = hook == null ? p -> { } : hook; }

    /** The vault itself is teleporting this player home right now. */
    public boolean isTravelling(UUID id) { return restoring.contains(id); }

    public boolean isStashed(UUID id) { return cache.containsKey(id) || onDisk.contains(id); }

    // ============================ tagging ============================

    /** Mark an item as game-issued. Tagged items are deleted wherever they turn up outside a match. */
    public ItemStack tag(ItemStack it) {
        if (it == null || it.isEmpty()) return it;
        it.editMeta(m -> m.getPersistentDataContainer().set(itemKey, PersistentDataType.BYTE, (byte) 1));
        return it;
    }

    public boolean isTagged(ItemStack it) {
        if (it == null || it.isEmpty()) return false;
        var pdc = it.getPersistentDataContainer();
        if (pdc.has(itemKey, PersistentDataType.BYTE)) return true;
        for (NamespacedKey k : extraKeys) if (pdc.has(k)) return true;
        return false;
    }

    // ============================ stash / restore ============================

    /**
     * Move the player's real state into the vault and leave them blank (survival, full health, empty
     * inventory, no effects). Returns false — and changes NOTHING — if a stash already exists, a restore
     * is pending, the player is already in a game world, or the write fails. MAIN THREAD.
     */
    public boolean stash(Player p, String matchId) {
        UUID id = p.getUniqueId();
        if (isStashed(id) && !pending.containsKey(id) && !inMatch.test(id) && !gameWorld.test(p.getWorld())) {
            recoverStaleStash(p, matchId);
        }
        if (isStashed(id) || pending.containsKey(id) || gameWorld.test(p.getWorld())) return false;
        p.closeInventory();
        StashedState s = StashedState.capture(p);
        try { writeAtomic(id, s); }
        catch (IOException e) {
            plugin.getLogger().severe("Vault: could not stash " + p.getName() + " — refusing to start them: " + e);
            return false;
        }
        cache.put(id, s);
        onDisk.add(id);
        p.getPersistentDataContainer().set(flagKey, PersistentDataType.STRING, matchId);
        p.getEnderChest().clear();
        wipe(p);
        return true;
    }

    /** Safely recover a stale or orphan stash when the player is outside any match and outside game worlds. */
    private void recoverStaleStash(Player p, String matchId) {
        UUID id = p.getUniqueId();
        boolean flagged = p.getPersistentDataContainer().has(flagKey, PersistentDataType.STRING);
        if (!flagged) {
            cache.remove(id);
            retire(id, ".orphan");
            plugin.getLogger().warning("Vault: retired stale orphan stash for " + p.getName() + " before " + matchId + ".");
            return;
        }
        StashedState s = cache.get(id);
        if (s == null && onDisk.contains(id)) {
            try { s = read(id); cache.put(id, s); }
            catch (IOException e) {
                plugin.getLogger().severe("Vault: stale stash for " + p.getName() + " is unreadable (" + e + ") — left on disk.");
                return;
            }
        }
        if (s == null) return;
        p.closeInventory();
        List<ItemStack> extras = new ArrayList<>();
        ItemStack cursor = p.getItemOnCursor();
        if (!cursor.isEmpty() && !isTagged(cursor)) extras.add(cursor);
        p.setItemOnCursor(null);
        for (ItemStack it : p.getInventory().getContents()) {
            if (it != null && !it.isEmpty() && !isTagged(it)) extras.add(it);
        }
        p.getInventory().clear();
        finish(p, s, p.getLocation(), extras);
        plugin.getLogger().warning("Vault: auto-recovered stale stash for " + p.getName() + " before " + matchId + ".");
    }

    /** Blank slate for a game: no items, no effects, survival, full health/hunger, no XP, dismounted. */
    public void wipe(Player p) {
        if (p.isInsideVehicle()) p.leaveVehicle();
        p.setItemOnCursor(null);
        p.getInventory().clear();
        p.getInventory().setHeldItemSlot(0);
        for (PotionEffect e : new ArrayList<>(p.getActivePotionEffects())) p.removePotionEffect(e.getType());
        p.setFireTicks(0);
        p.setFallDistance(0);
        p.setGameMode(GameMode.SURVIVAL);
        p.setAllowFlight(false);
        p.setFlying(false);
        p.setAbsorptionAmount(0.0);
        AttributeInstance hp = p.getAttribute(Attribute.MAX_HEALTH);
        if (hp != null) {
            hp.setBaseValue(20.0);
            p.setHealth(hp.getValue());
        } else {
            p.setHealth(20.0);
        }
        p.setFoodLevel(20);
        p.setSaturation(5f);
        p.setExp(0f);
        p.setLevel(0);
    }

    /** Change kits without discarding items delivered by other plugins during this match. */
    public boolean wipeForNewKit(Player p) {
        p.closeInventory();
        List<ItemStack> extras = new ArrayList<>();
        ItemStack cursor = p.getItemOnCursor();
        if (!cursor.isEmpty() && !isTagged(cursor)) extras.add(cursor);
        for (ItemStack item : p.getInventory().getContents()) {
            if (item != null && !item.isEmpty() && !isTagged(item)) extras.add(item);
        }
        if (!extras.isEmpty()) {
            if (keepForeign(p.getUniqueId(), extras) == null) return false;
            p.sendMessage("§7Items delivered during the match were saved - staff can return them to you.");
        }
        wipe(p);
        return true;
    }

    /**
     * Give the player back everything the vault holds, merging any untagged (outside-delivered) items on top.
     * Returns false if there was nothing to restore. MAIN THREAD; safe inside PlayerQuitEvent.
     *
     * <p>Order matters with per-world inventory plugins (Multiverse-Inventories, PerWorldInventory...), which swap
     * the whole inventory on a world change: the player travels home with an EMPTY inventory first, and the real
     * items are only put back once they are verifiably out of the game worlds. If another plugin refuses the
     * teleport (combat tag, a seat, a region rule...), nothing is handed out in the game world: the stash stays on
     * disk and the trip home is retried every half second.
     */
    public boolean restore(Player p) {
        UUID id = p.getUniqueId();
        StashedState s = cache.get(id);
        if (s == null && onDisk.contains(id)) {
            try { s = read(id); cache.put(id, s); }
            catch (IOException e) {
                plugin.getLogger().severe("Vault: stash for " + p.getName() + " is unreadable (" + e
                        + ") — left on disk for manual recovery.");
                return false;
            }
        }
        if (s == null) { stripTagged(p); clearFlag(p); return false; }
        if (pending.containsKey(id)) return true;                      // already on its way home

        p.closeInventory();
        List<ItemStack> extras = new ArrayList<>();
        ItemStack cursor = p.getItemOnCursor();
        if (!cursor.isEmpty() && !isTagged(cursor)) extras.add(cursor);
        p.setItemOnCursor(null);
        for (ItemStack it : p.getInventory().getContents()) {
            if (it != null && !it.isEmpty() && !isTagged(it)) extras.add(it);
        }
        p.getInventory().clear();                                       // what a per-world plugin saves for the game world

        Location back = home(s.location());
        if (travel(p, back)) { finish(p, s, back, extras); return true; }

        pending.put(id, extras);
        plugin.getLogger().warning("Vault: the trip home for " + p.getName() + " was refused (" + why(p)
                + ") - their items stay in the vault until they are out; retrying.");
        p.sendMessage("§7Taking you back... your items return as soon as you're out of the game world.");
        final StashedState st = s;
        new org.bukkit.scheduler.BukkitRunnable() {
            int tries = 0;
            @Override public void run() {
                if (!pending.containsKey(id)) { cancel(); return; }
                if (!p.isOnline()) { cancel(); return; }               // quit: onQuitPending put extras back; join recovery restores
                if (inMatch.test(id)) return;                           // pulled into something else meanwhile: wait
                tries++;
                Location to = tries > 6 ? home(null) : back;            // after 3 s: the main spawn instead
                if (travel(p, to)) { cancel(); finish(p, st, to, pending.remove(id)); return; }
                if (tries == 20) plugin.getLogger().severe("Vault: still can't move " + p.getName() + " out of "
                        + p.getWorld().getName() + " (" + why(p) + "). Items are safe in stash/" + id + ".dat.");
            }
        }.runTaskTimer(plugin, 10L, 10L);
        return true;
    }

    /** Teleport home; true only when the player really ended up outside the game worlds. */
    private boolean travel(Player p, Location to) {
        UUID id = p.getUniqueId();
        if (p.isDead()) p.spigot().respawn();
        if (p.getGameMode() == GameMode.SPECTATOR && p.getSpectatorTarget() != null) p.setSpectatorTarget(null);
        if (p.isInsideVehicle()) p.leaveVehicle();
        try { beforeTravel.accept(p); } catch (RuntimeException ignored) { }
        restoring.add(id);
        try { p.teleport(to, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN); }
        finally { restoring.remove(id); }
        return !gameWorld.test(p.getWorld()) && p.getWorld().equals(to.getWorld());
    }

    private static String why(Player p) {
        return "in " + p.getWorld().getName() + (p.isDead() ? ", dead" : "") + (p.isInsideVehicle() ? ", riding" : "")
                + ", " + p.getGameMode().name().toLowerCase();
    }

    private void finish(Player p, StashedState s, Location back, List<ItemStack> extras) {
        UUID id = p.getUniqueId();
        List<ItemStack> all = new ArrayList<>(extras == null ? List.of() : extras);
        // whatever a per-world plugin loaded on arrival is the player's too (normally nothing: saved right after the wipe)
        ItemStack cursor = p.getItemOnCursor();
        if (!cursor.isEmpty() && !isTagged(cursor)) all.add(cursor);
        p.setItemOnCursor(null);
        for (ItemStack it : p.getInventory().getContents()) if (it != null && !it.isEmpty() && !isTagged(it)) all.add(it);
        if (s.hasEnderChest) {
            for (ItemStack it : p.getEnderChest().getContents()) if (it != null && !it.isEmpty() && !isTagged(it)) all.add(it);
            p.getEnderChest().setContents(s.enderContents());
        }
        p.getInventory().setContents(s.contents());
        s.applyStats(p);
        if (!all.isEmpty()) {
            Map<Integer, ItemStack> left = p.getInventory().addItem(all.toArray(new ItemStack[0]));
            for (ItemStack it : left.values()) p.getWorld().dropItemNaturally(p.getLocation(), it);
        }
        s.remountVehicle(p);
        cache.remove(id);
        clearFlag(p);
        p.updateInventory();
        p.saveData();   // player file now authoritative BEFORE the stash is retired
        retire(id, ".last");
    }

    /** Quit while the trip home is pending: outside deliveries go back into the inventory (saved with the player). */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuitPending(org.bukkit.event.player.PlayerQuitEvent e) {
        List<ItemStack> extras = pending.remove(e.getPlayer().getUniqueId());
        if (extras != null && !extras.isEmpty()) e.getPlayer().getInventory().addItem(extras.toArray(new ItemStack[0]));
    }

    // ============================ crash recovery + sweeper ============================

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        boolean flagged = p.getPersistentDataContainer().has(flagKey, PersistentDataType.STRING);
        boolean stashed = isStashed(id);
        if (flagged && stashed) {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!p.isOnline() || inMatch.test(id)) return;
                if (p.isDead()) p.spigot().respawn();
                restore(p);
                p.sendMessage("§7Your items and position from before your last game were restored.");
            });
        } else if (flagged) {
            plugin.getLogger().severe("Vault: " + p.getName() + " carried the in-match flag with no stash on disk — game items stripped.");
            stripTagged(p);
            clearFlag(p);
        } else if (stashed) {
            // The player file was never saved after the wipe, so it still holds the real items.
            cache.remove(id);
            retire(id, ".orphan");
            plugin.getLogger().warning("Vault: orphan stash for " + p.getName() + " parked as .orphan (player file already authoritative).");
        } else {
            stripTagged(p);
        }
    }

    /**
     * A stashed player changed worlds (into a game / lobby / hall world, or between them). A per-world inventory
     * plugin may just have loaded a stored profile for that world - real items that must not exist next to the
     * stash (they'd be merged back on restore = a dupe). Anything not issued by the owning plugin goes.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent e) {
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        if (restoring.contains(id) || !isStashed(id)) return;
        ItemStack[] c = p.getInventory().getContents();
        List<ItemStack> foreign = new ArrayList<>();
        for (int i = 0; i < c.length; i++) if (c[i] != null && !c[i].isEmpty() && !ours(c[i])) { foreign.add(c[i]); c[i] = null; }
        if (!ours(p.getItemOnCursor())) { foreign.add(p.getItemOnCursor()); p.setItemOnCursor(null); }
        if (!foreign.isEmpty()) {
            File f = keepForeign(id, foreign);
            p.getInventory().setContents(c);
            plugin.getLogger().info("Vault: took " + foreign.size() + " foreign stack(s) another plugin gave " + p.getName()
                    + " on entering " + p.getWorld().getName() + " - kept in " + (f != null ? f.getName() : "(write failed!)")
                    + "; /mg admin recover " + p.getName() + " gives them back.");
        }
    }

    /**
     * Safety net: someone who is in a game world but NOT in a game (wandered in, a failed teleport home) never dies
     * to the void there - they are sent to spawn instead, items kept.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onVoid(EntityDamageEvent e) {
        if (e.getCause() != EntityDamageEvent.DamageCause.VOID || !(e.getEntity() instanceof Player p)) return;
        if (!gameWorld.test(p.getWorld()) || inMatch.test(p.getUniqueId())) return;
        e.setCancelled(true);
        p.setFallDistance(0);
        if (pending.containsKey(p.getUniqueId())) {                    // on its way home: hold them up meanwhile
            Location here = p.getLocation(); here.setY(p.getWorld().getMinHeight() + 80);
            p.teleport(here);
        } else p.teleport(home(null));
        p.setFallDistance(0);
    }

    // ============================ foreign-item recovery ============================

    /** Writes stacks that were taken from a player to {@code stash/<uuid>-<time>.foreign} (never deleted). */
    private File keepForeign(UUID id, List<ItemStack> items) {
        File f = new File(dir, id + "-" + System.currentTimeMillis() + ".foreign");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(f)))) {
            out.writeInt(items.size());
            for (ItemStack it : items) { byte[] b = it.serializeAsBytes(); out.writeInt(b.length); out.write(b); }
            return f;
        } catch (IOException e) {
            plugin.getLogger().severe("Vault: could not save foreign items of " + id + ": " + e);
            return null;
        }
    }

    /** Every not-yet-given .foreign file of this player, oldest first. */
    public List<File> foreignFiles(UUID id) {
        File[] fs = dir.listFiles((d, n) -> n.startsWith(id + "-") && n.endsWith(".foreign"));
        List<File> out = new ArrayList<>(fs == null ? List.of() : List.of(fs));
        out.sort(java.util.Comparator.comparing(File::getName));
        return out;
    }

    /** Hands every kept foreign stack back (overflow dropped at their feet); files become {@code .given}. */
    public int giveForeign(Player p) {
        int n = 0;
        for (File f : foreignFiles(p.getUniqueId())) {
            List<ItemStack> items = new ArrayList<>();
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
                int c = in.readInt();
                for (int i = 0; i < c; i++) { byte[] b = new byte[in.readInt()]; in.readFully(b); items.add(ItemStack.deserializeBytes(b)); }
            } catch (IOException e) {
                plugin.getLogger().severe("Vault: unreadable " + f.getName() + ": " + e);
                continue;
            }
            File done = new File(dir, f.getName().replace(".foreign", ".given"));
            if (!f.renameTo(done)) { plugin.getLogger().severe("Vault: could not mark " + f.getName() + " as given - skipped."); continue; }
            Map<Integer, ItemStack> left = p.getInventory().addItem(items.toArray(new ItemStack[0]));
            for (ItemStack it : left.values()) p.getWorld().dropItemNaturally(p.getLocation(), it);
            n += items.size();
        }
        p.saveData();
        return n;
    }

    /** Issued by the owning plugin: game items, lobby items, anything carrying one of this plugin's PDC keys. */
    private boolean ours(ItemStack it) {
        if (it == null || it.isEmpty()) return true;
        if (isTagged(it)) return true;
        String ns = itemKey.getNamespace();
        for (NamespacedKey k : it.getPersistentDataContainer().getKeys()) if (k.getNamespace().equals(ns)) return true;
        return false;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent e) {
        if (!(e.getPlayer() instanceof Player p) || inMatch.test(p.getUniqueId())) return;
        stripTagged(p);
        strip(e.getInventory());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent e) {
        if (!(e.getEntity() instanceof Player p) || inMatch.test(p.getUniqueId())) return;
        if (isTagged(e.getItem().getItemStack())) { e.setCancelled(true); e.getItem().remove(); }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onHopper(InventoryMoveItemEvent e) {
        if (isTagged(e.getItem())) e.setCancelled(true);
    }

    public void stripTagged(Player p) {
        strip(p.getInventory());
        if (isTagged(p.getItemOnCursor())) p.setItemOnCursor(null);
    }

    private void strip(Inventory inv) {
        ItemStack[] c = inv.getContents();
        boolean changed = false;
        for (int i = 0; i < c.length; i++) if (isTagged(c[i])) { c[i] = null; changed = true; }
        if (changed) inv.setContents(c);
    }

    private void clearFlag(Player p) { p.getPersistentDataContainer().remove(flagKey); }

    // ============================ disk ============================

    private File file(UUID id) { return new File(dir, id + ".dat"); }

    private void writeAtomic(UUID id, StashedState s) throws IOException {
        File tmp = new File(dir, id + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp);
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(fos))) {
            out.writeUTF(MAGIC);
            out.writeInt(FORMAT);
            s.write(out);
            out.flush();
            fos.getFD().sync();
        }
        Files.move(tmp.toPath(), file(id).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private StashedState read(UUID id) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file(id))))) {
            if (!MAGIC.equals(in.readUTF())) throw new IOException("bad magic");
            int ver = in.readInt();
            if (ver != 1 && ver != FORMAT) throw new IOException("unsupported format: " + ver);
            return StashedState.read(in, ver);
        }
    }

    private void retire(UUID id, String suffix) {
        onDisk.remove(id);
        File f = file(id);
        if (!f.isFile()) return;
        File to = new File(dir, id + suffix);
        if (to.exists()) to = new File(dir, id + "-" + System.currentTimeMillis() + suffix);   // keep every old one
        try { Files.move(f.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING); }
        catch (IOException e) { plugin.getLogger().warning("Vault: could not retire stash " + f.getName() + ": " + e); }
    }
}
