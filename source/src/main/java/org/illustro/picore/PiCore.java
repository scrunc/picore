package org.illustro.picore;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.java.JavaPlugin;
import org.illustro.picore.menu.PiMenuGuard;
import org.illustro.picore.updater.ClientRegistration;
import org.illustro.picore.updater.PiCoreUpdater;
import org.illustro.picore.updater.UpdateRegistry;
import org.illustro.picore.updater.gui.PiCoreUpdateGUI;
import org.illustro.picore.world.VoidChunkGenerator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * PiCore - Central Core & Unified Framework.
 * Powers menus, security guards, update coordination, and shared services across custom plugins.
 */
public class PiCore extends JavaPlugin implements org.bukkit.command.TabExecutor {

    private static PiCore instance;

    private UpdateRegistry updateRegistry;
    private PiCoreUpdater updater;
    private org.illustro.picore.dynvar.DynVarManager dynVarManager;
    private org.illustro.picore.glipho.GliphoRegistry gliphoRegistry;
    private org.illustro.picore.glipho.GliphoRenderer gliphoRenderer;
    private org.illustro.picore.morph.PiMorphService morph;
    private org.illustro.picore.audio.PiAudioService audio;
    private org.illustro.picore.music.PiMusic music;
    private org.illustro.picore.cinematic.PiCinematicService cinematic;
    private org.illustro.picore.cinematic.CinematicLibrary cinemas;
    private org.illustro.picore.entrance.PiEntrances entrances;
    private org.illustro.picore.entrance.PiWarps warps;
    private org.illustro.picore.entrance.PiEffectsMenu effectsMenu;
    private org.illustro.picore.screen.PiScreenService screens;
    private org.illustro.picore.model.PiModelService models;
    private org.illustro.picore.pack.PiPackService packs;
    private org.illustro.picore.dialog.PiDialogService dialogs;
    private volatile org.illustro.picore.skills.PiSkillsService skills;   // built on first getSkills() (ADR 0121)
    private volatile org.illustro.picore.mob.PiMobService mobs;           // built on first getMobs() (ADR 0140)
    private org.illustro.picore.world.PiWorlds worlds;                    // shared world + instance-slot management (ADR 0140)
    private org.illustro.picore.device.DevicePromptService devicePrompt;  // packet-level Java PC/Mobile selector (disabled by default)

    public static PiCore getInstance() {
        return instance;
    }

    public UpdateRegistry getUpdateRegistry() {
        return updateRegistry;
    }

    public PiCoreUpdater getUpdater() {
        return updater;
    }

    public org.illustro.picore.dynvar.DynVarManager getDynVarManager() {
        return dynVarManager;
    }

    /** The arena-morph engine, or null when {@code modules.morph} is off. Also published as a Bukkit service. */
    public org.illustro.picore.morph.PiMorph getMorph() {
        return morph;
    }

    /** The voice-chat audio bridge, or null when {@code modules.audio} is off. Also published as a Bukkit service. */
    public org.illustro.picore.audio.PiAudio getAudio() {
        return audio;
    }

    /** The cinematic camera engine, or null when {@code modules.cinematic} is off. Also published as a Bukkit service. */
    public org.illustro.picore.cinematic.PiCinematic getCinematic() {
        return cinematic;
    }

    /** In-world map screens, or null when {@code modules.screen} is off. Also published as a Bukkit service. */
    public org.illustro.picore.screen.PiScreens getScreens() {
        return screens;
    }

    /** Packet-only 3D model, animation, cue, moving-entity, and button engine, or null when {@code modules.models} is off. */
    public org.illustro.picore.model.PiModels getModels() {
        return models;
    }

    /** Extra per-player resource packs on top of the server's main pack, or null when {@code modules.packs} is off. Also a Bukkit service. */
    public org.illustro.picore.pack.PiPacks getPacks() {
        return packs;
    }

    /** Custom pixel-addressed Dialog UI & GUI-width scaler engine, or null when {@code modules.dialogs} is off. Also a Bukkit service. */
    public org.illustro.picore.dialog.PiDialogs getDialogs() {
        return dialogs;
    }

    /**
     * Data-driven skill kits (ADR 0121), or null when {@code modules.skills} is off. Built on the FIRST call - a
     * server where no plugin asks never parses a kit, registers a listener or runs a task for it.
     */
    public org.illustro.picore.skills.PiSkills getSkills() {
        var s = skills;
        if (s != null || !isEnabled() || !getConfig().getBoolean("modules.skills", true)) return s;
        synchronized (this) {
            if (skills == null) {
                skills = new org.illustro.picore.skills.PiSkillsService(this);
                getServer().getServicesManager().register(org.illustro.picore.skills.PiSkills.class, skills, this,
                        org.bukkit.plugin.ServicePriority.Normal);
                getLogger().info("[PiSkills] Started on demand.");
            }
            return skills;
        }
    }

    /**
     * Modelled mobs (ADR 0140): Blockbench models on hidden vanilla bodies, fighting with PiSkills kits. Null when
     * {@code modules.mobs} (or models / skills) is off. Built on the FIRST call, like PiSkills.
     */
    public org.illustro.picore.mob.PiMobs getMobs() {
        var m = mobs;
        if (m != null || !isEnabled() || !getConfig().getBoolean("modules.mobs", true) || models == null) return m;
        if (getSkills() == null) return null;
        synchronized (this) {
            if (mobs == null) {
                mobs = new org.illustro.picore.mob.PiMobService(this);
                getServer().getServicesManager().register(org.illustro.picore.mob.PiMobs.class, mobs, this,
                        org.bukkit.plugin.ServicePriority.Normal);
                getLogger().info("[PiMobs] Started on demand.");
            }
            return mobs;
        }
    }

    /** Managed arena / instance worlds and their slot grids (ADR 0140). Never null while PiCore is enabled. */
    public org.illustro.picore.world.PiWorlds getWorlds() { return worlds; }

    /** Packet-level Java device selector (PC vs Mobile), disabled by default in config.yml. */
    public org.illustro.picore.device.DevicePromptService getDevicePrompt() { return devicePrompt; }

    /** Shared ffmpeg/yt-dlp locator, or null when {@code modules.audio} is off. */
    public org.illustro.picore.audio.MediaTools getMediaTools() {
        return audio == null ? null : audio.media();
    }

    @Override
    public ChunkGenerator getDefaultWorldGenerator(String worldName, String id) {
        return "void".equalsIgnoreCase(id) ? VoidChunkGenerator.INSTANCE : null;
    }

    @Override
    public void onEnable() {
        instance = this;

        saveDefaultConfig();

        // 1. Initialize Updater and Registry
        this.updateRegistry = UpdateRegistry.getInstance();
        this.updater = new PiCoreUpdater(this);

        // 2. Register Server-wide 3-Tier Menu Security Guard & Prompt Listener
        getServer().getPluginManager().registerEvents(new PiMenuGuard(), this);
        org.illustro.picore.menu.PiPrompt.register(this);

        // 3. Register Commands & Tab Completer
        if (getCommand("picore") != null) {
            getCommand("picore").setExecutor(this);
            getCommand("picore").setTabCompleter(this);
        }

        // 3b. Initialize PrimalVar System & Hook PlaceholderAPI
        this.dynVarManager = new org.illustro.picore.dynvar.DynVarManager(this);
        org.illustro.picore.dynvar.DynVarCommand dvc = new org.illustro.picore.dynvar.DynVarCommand(this, this.dynVarManager);
        if (getCommand("primalvar") != null) {
            getCommand("primalvar").setExecutor(dvc);
            getCommand("primalvar").setTabCompleter(dvc);
        } else if (getCommand("dynvar") != null) {
            getCommand("dynvar").setExecutor(dvc);
            getCommand("dynvar").setTabCompleter(dvc);
        }
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            new org.illustro.picore.dynvar.DynVarExpansion(this, this.dynVarManager).register();
            getLogger().info("[PrimalVar] Hooked into PlaceholderAPI (%picore_s_*, %picore_p_*, %picore_l_*, %picore_math:*).");
        }

        // 3b2. Initialize PiGlipho (packless MC 1.21.9+ sprite & placeholder encaser engine)
        org.illustro.picore.glipho.GliphoSprites.load(getServer().getMinecraftVersion());
        this.gliphoRegistry = new org.illustro.picore.glipho.GliphoRegistry(this);
        this.gliphoRenderer = new org.illustro.picore.glipho.GliphoRenderer(this.gliphoRegistry);
        org.illustro.picore.glipho.PiGlipho.init(this.gliphoRegistry, this.gliphoRenderer);
        org.illustro.picore.glipho.GliphoCommand gliphoCmd = new org.illustro.picore.glipho.GliphoCommand(this, this.gliphoRegistry, this.gliphoRenderer);
        if (getCommand("piglipho") != null) {
            getCommand("piglipho").setExecutor(gliphoCmd);
            getCommand("piglipho").setTabCompleter(gliphoCmd);
        }
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            new org.illustro.picore.glipho.GliphoExpansion(this, this.gliphoRenderer).register();
            getLogger().info("[PiGlipho] Hooked into PlaceholderAPI (%piglipho_*%) — "
                    + gliphoRegistry.fontNames().size() + " fonts, "
                    + gliphoRegistry.iconNames().size() + " icons, "
                    + org.illustro.picore.glipho.GliphoSprites.count() + " vanilla sprites, "
                    + gliphoRegistry.encaserNames().size() + " encasers.");
        }

        // 3c. Optional engines, published as Bukkit services
        this.worlds = new org.illustro.picore.world.PiWorlds(this);
        if (getConfig().getBoolean("modules.morph", true)) {
            this.morph = new org.illustro.picore.morph.PiMorphService(this);
        }
        if (getConfig().getBoolean("modules.audio", true)) {
            this.audio = new org.illustro.picore.audio.PiAudioService(this);
            if (getConfig().getBoolean("modules.music", true)) {
                this.music = new org.illustro.picore.music.PiMusic(this, this.audio);
            }
        }
        if (getConfig().getBoolean("modules.cinematic", true)) {
            this.cinematic = new org.illustro.picore.cinematic.PiCinematicService(this);
            this.cinemas = new org.illustro.picore.cinematic.CinematicLibrary(this, cinematic);   // saved cinematics + first-join tour
        }
        if (getConfig().getBoolean("modules.screen", true)) {
            this.screens = new org.illustro.picore.screen.PiScreenService(this);
        }
        if (getConfig().getBoolean("modules.models", true)) {
            this.models = new org.illustro.picore.model.PiModelService(this);
        }
        if (getConfig().getBoolean("modules.packs", true)) {
            this.packs = new org.illustro.picore.pack.PiPackService(this);
        }
        if (getConfig().getBoolean("modules.dialogs", true)) {
            this.dialogs = new org.illustro.picore.dialog.PiDialogService(this);
        }
        this.entrances = new org.illustro.picore.entrance.PiEntrances(this);
        this.warps = new org.illustro.picore.entrance.PiWarps(this);
        this.effectsMenu = new org.illustro.picore.entrance.PiEffectsMenu(this, this.entrances);
        this.devicePrompt = new org.illustro.picore.device.DevicePromptService(this, this.dynVarManager);
        if (getCommand("device") != null) {
            getCommand("device").setExecutor((sender, cmd, label, args) -> this.devicePrompt.playerCommand(sender));
        }
        if (getCommand("effects") != null) {
            getCommand("effects").setExecutor(this.effectsMenu);
            getCommand("effects").setTabCompleter(this.effectsMenu);
        }

        // 4. Initial async release & compatibility scan based on config
        boolean autoCheck = getConfig().getBoolean("updater.auto-check-on-boot", true);
        int intervalMinutes = getConfig().getInt("updater.check-interval-minutes", 360);

        if (autoCheck) {
            Bukkit.getScheduler().runTaskLater(this, () -> {
                updater.checkAllAsync(null);
            }, 200L);

            if (intervalMinutes > 0) {
                long intervalTicks = intervalMinutes * 60L * 20L;
                Bukkit.getScheduler().runTaskTimer(this, () -> {
                    updater.checkAllAsync(null);
                }, intervalTicks, intervalTicks);
            }
        }

        // 5. Alert administrators on join if updates are available
        getServer().getPluginManager().registerEvents(new org.bukkit.event.Listener() {
            @org.bukkit.event.EventHandler
            public void onPlayerJoin(org.bukkit.event.player.PlayerJoinEvent e) {
                Bukkit.getScheduler().runTaskLater(PiCore.this, () -> {
                    if (e.getPlayer().isOnline()) {
                        updater.alertAdminIfOutdated(e.getPlayer());
                    }
                }, 40L);
            }
        }, this);

        getLogger().info("=========================================");
        getLogger().info("       PiCore v" + getDescription().getVersion() + " (Unified Spine)     ");
        getLogger().info("   Menu Guard, Auto-Updater & Health OK  ");
        getLogger().info("=========================================");
    }

    @Override
    public void onDisable() {
        // Each step on its own: one failing must not cost the later ones (saved data, players still in a cinematic).
        stop("menus", PiMenuGuard::closeAllOnShutdown);
        if (dynVarManager != null) stop("variables", dynVarManager::shutdown);
        if (morph != null) { stop("morph", morph::shutdown); morph = null; }
        if (music != null) { stop("music", music::shutdown); music = null; }
        if (audio != null) { stop("audio", audio::shutdown); audio = null; }
        if (screens != null) { stop("screens", screens::shutdown); screens = null; }
        if (models != null) { stop("models", models::shutdown); models = null; }
        if (mobs != null) { stop("mobs", mobs::shutdown); mobs = null; }          // before skills: mobs hold skill sessions
        if (worlds != null) { stop("worlds", worlds::shutdown); worlds = null; }
        if (skills != null) { stop("skills", skills::shutdown); skills = null; }
        if (dialogs != null) { stop("dialogs", dialogs::shutdown); dialogs = null; }
        if (packs != null) { stop("packs", packs::shutdown); packs = null; }
        if (cinemas != null) { stop("cinemas", cinemas::shutdown); cinemas = null; }
        if (cinematic != null) { stop("cinematic", cinematic::shutdown); cinematic = null; }   // viewers get camera, game mode and position back
        if (effectsMenu != null) { stop("effects menu", effectsMenu::shutdown); effectsMenu = null; }
        if (devicePrompt != null) { stop("device prompt", devicePrompt::shutdown); devicePrompt = null; }
        if (entrances != null) { stop("entrances", entrances::shutdown); entrances = null; }
        if (warps != null) { stop("warps", warps::shutdown); warps = null; }
        getLogger().info("PiCore disabled.");
        instance = null;
    }

    private void stop(String part, Runnable shutdown) {
        try {
            shutdown.run();
        } catch (Throwable t) {
            getLogger().log(java.util.logging.Level.SEVERE, "Shutting down " + part + " failed", t);
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            sendCompatibilityStatus(sender);
            return true;
        }

        String sub = args[0].toLowerCase();
        if ((sub.equals("cinema") || sub.equals("cine")) && cinemas != null) return cinemas.command(sender, args);
        if (sub.equals("device") && devicePrompt != null) return devicePrompt.command(sender, args);
        switch (sub) {
            case "gui":
            case "menu":
                if (!(sender instanceof Player)) {
                    sender.sendMessage(ChatColor.RED + "GUI can only be opened by players. Use /picore status from console.");
                    return true;
                }
                PiCoreUpdateGUI.open((Player) sender);
                return true;

            case "check":
                sender.sendMessage(ChatColor.AQUA + "Initiating async GitHub check for PiCore and registered modules...");
                updater.checkAllAsync(ok -> {
                    sender.sendMessage(ChatColor.GREEN + "Scan complete! Showing updated status:");
                    sendCompatibilityStatus(sender);
                });
                return true;

            case "update":
                if (!updater.isCoreUpdateAvailable()) {
                    sender.sendMessage(ChatColor.GREEN + "PiCore is already on the latest version (v" + getDescription().getVersion() + ").");
                    return true;
                }
                sender.sendMessage(ChatColor.AQUA + "Staging PiCore update to /plugins/update/...");
                updater.stageCoreUpdateAsync(ok -> {
                    if (ok) {
                        sender.sendMessage(ChatColor.GREEN + "✔ PiCore v" + updater.getLatestCoreVersion() + " staged! It will apply on next restart.");
                    } else {
                        sender.sendMessage(ChatColor.RED + "✖ Failed to stage PiCore update. Check server logs.");
                    }
                });
                return true;

            case "packs":
            case "pack":
                return packsCommand(sender, args);

            case "skills":
                return skillsCommand(sender, args);

            case "settings":
                if (!(sender instanceof Player p)) {
                    sender.sendMessage(ChatColor.RED + "Settings GUI can only be opened by players.");
                    return true;
                }
                org.illustro.picore.model.PiCoreSettingsGUI.openCategories(p);
                return true;

            case "reload":
                reloadConfig();
                if (morph != null) morph.reload();
                if (models != null) models.reloadSettings();
                if (music != null) music.reload();
                if (packs != null) packs.reload();
                if (devicePrompt != null) devicePrompt.reload();
                int morphCount = morph != null ? morph.styleCount() : 0;
                int entranceCount = entrances != null ? entrances.reload() : 0;
                sender.sendMessage(ChatColor.GREEN + "Reloaded PiCore config, " + morphCount + " morphs, and " + entranceCount + " entrances.");
                return true;

            default:
                sender.sendMessage(ChatColor.RED + "Unknown argument. Usage: /picore [status | gui | settings | packs | skills | cinema | device | check | update | reload]");
                return true;
        }
    }

    /** {@code /picore skills [list | check <kit> | reload <kit>]} - never starts the module just to show status. */
    private boolean skillsCommand(CommandSender sender, String[] args) {
        String op = args.length > 1 ? args[1].toLowerCase() : "";
        if (skills == null && !op.equals("check") && !op.equals("list")) {
            sender.sendMessage(ChatColor.GRAY + "PiSkills is not running (no plugin has asked for it yet).");
            return true;
        }
        var s = (org.illustro.picore.skills.PiSkillsService) getSkills();
        if (s == null) { sender.sendMessage(ChatColor.RED + "PiSkills is off (modules.skills: false)."); return true; }
        switch (op) {
            case "list" -> sender.sendMessage(ChatColor.AQUA + "Kits: " + ChatColor.WHITE + String.join(", ", s.kitIds()));
            case "check" -> {
                if (args.length < 3) { sender.sendMessage(ChatColor.RED + "/picore skills check <kit>"); return true; }
                for (String line : s.check(args[2])) sender.sendMessage(ChatColor.GRAY + "• " + line);
            }
            case "reload" -> {
                if (args.length < 3) { sender.sendMessage(ChatColor.RED + "/picore skills reload <kit>"); return true; }
                s.reload(args[2]);
                sender.sendMessage(ChatColor.GREEN + "Kit '" + args[2] + "' will be re-read on its next use (kits in use are kept).");
            }
            default -> {
                for (String line : s.describe().split("\n")) sender.sendMessage(ChatColor.GRAY + line);
            }
        }
        return true;
    }

    private void sendCompatibilityStatus(CommandSender sender) {
        String coreVer = getDescription().getVersion();
        boolean coreUpdate = updater.isCoreUpdateAvailable();

        sender.sendMessage(ChatColor.DARK_GRAY + "«" + ChatColor.AQUA + ChatColor.BOLD + "PiCore Ecosystem Health" + ChatColor.DARK_GRAY + "»");
        sender.sendMessage(ChatColor.GRAY + "• Core: " + ChatColor.AQUA + "PiCore " + ChatColor.WHITE + "v" + coreVer
                + " " + (coreUpdate ? ChatColor.GOLD + "[UPDATE AVAILABLE: v" + updater.getLatestCoreVersion() + "]" : ChatColor.GREEN + "[UP TO DATE]"));

        int clientCount = updateRegistry.getClientCount();
        sender.sendMessage(ChatColor.GRAY + "• Connected Modules (" + ChatColor.YELLOW + clientCount + ChatColor.GRAY + "):");

        if (clientCount == 0) {
            sender.sendMessage(ChatColor.DARK_GRAY + "  (No downstream plugins registered yet)");
        } else {
            for (ClientRegistration c : updateRegistry.getAllClients()) {
                String latest = (c.getLatestReleaseVersion() != null) ? ChatColor.GRAY + " (Latest: " + ChatColor.GOLD + "v" + c.getLatestReleaseVersion() + ChatColor.GRAY + ")" : "";
                String req = ChatColor.GRAY + "(Req Core: " + ChatColor.AQUA + "v" + c.getMinCoreVersion() + ChatColor.GRAY + ")";
                sender.sendMessage(ChatColor.DARK_GRAY + "  • " + ChatColor.YELLOW + c.getClientName()
                        + ChatColor.WHITE + " v" + c.getInstalledVersion() + latest + " " + req + " ➔ " + c.getStatus().getBadge());
            }
        }

        if (sender instanceof Player) {
            sender.sendMessage(ChatColor.GRAY + "Type " + ChatColor.YELLOW + "/picore gui" + ChatColor.GRAY + " for the interactive visual dashboard.");
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> subs = List.of("status", "gui", "settings", "check", "update", "reload", "cinema", "packs", "skills", "device");
            String prefix = args[0].toLowerCase();
            List<String> matched = new ArrayList<>();
            for (String s : subs) {
                if (s.startsWith(prefix)) matched.add(s);
            }
            return matched;
        }
        if (args.length >= 2 && (args[0].equalsIgnoreCase("packs") || args[0].equalsIgnoreCase("pack")) && packs != null) {
            String last = args[args.length - 1].toLowerCase();
            List<String> opts = new ArrayList<>();
            if (args.length == 2) opts.addAll(List.of("list", "build", "glyphs", "export", "reload", "send", "unload", "status"));
            else if (args.length == 3 && args[1].equalsIgnoreCase("build")) opts.add("push");
            else if (args.length == 3 && args[1].equalsIgnoreCase("export")) opts.add("itemsadder");
            else if (args.length == 3) for (Player pl : Bukkit.getOnlinePlayers()) opts.add(pl.getName());
            else if (args.length == 4) for (var pk : packs.packs()) opts.add(pk.key());
            List<String> out = new ArrayList<>();
            for (String s : opts) if (s.toLowerCase().startsWith(last)) out.add(s);
            return out;
        }
        if (args.length >= 2 && (args[0].equalsIgnoreCase("cinema") || args[0].equalsIgnoreCase("cine")) && cinemas != null) {
            String last = args[args.length - 1].toLowerCase();
            List<String> out = new ArrayList<>();
            for (String s : cinemas.complete(args)) if (s.toLowerCase().startsWith(last)) out.add(s);
            return out;
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("device") && devicePrompt != null) {
            String last = args[args.length - 1].toLowerCase();
            List<String> out = new ArrayList<>();
            for (String s : devicePrompt.complete(args)) if (s.toLowerCase().startsWith(last)) out.add(s);
            return out;
        }
        return Collections.emptyList();
    }

    /** /picore packs [list | build [push] | glyphs [page] | export itemsadder [ns] | reload | send <player> <owner:id> | unload <player> <owner:id> | status <player>] */
    private boolean packsCommand(CommandSender sender, String[] args) {
        if (packs == null) {
            sender.sendMessage(ChatColor.RED + "The packs module is off (modules.packs).");
            return true;
        }
        String op = args.length < 2 ? "list" : args[1].toLowerCase();
        if (op.equals("list")) {
            for (String line : packs.describe()) sender.sendMessage(line);
            return true;
        }
        if (op.equals("build")) {
            boolean push = args.length >= 3 && (args[2].equalsIgnoreCase("push") || args[2].equalsIgnoreCase("--push"));
            var res = packs.buildAndReload(push);
            sender.sendMessage((res.ok() ? ChatColor.GREEN : ChatColor.RED) + "[PiPacks] " + res.message()
                    + (push && res.ok() ? ChatColor.GRAY + " Pushed to online players." : ""));
            return true;
        }
        if (op.equals("reload")) {
            reloadConfig();
            int n = packs.reload();
            sender.sendMessage(ChatColor.GREEN + "[PiPacks] Reloaded (" + n + " pack(s), " + packs.compiler().allGlyphs().size() + " glyph(s)).");
            return true;
        }
        if (op.equals("glyphs")) {
            var all = new ArrayList<>(packs.compiler().allGlyphs().values());
            if (all.isEmpty()) {
                sender.sendMessage(ChatColor.GRAY + "[PiPacks] No glyphs registered. Add YAML files in plugins/PiCore/glyphs/ and run /picore packs build.");
                return true;
            }
            int page = 1;
            if (args.length >= 3) { try { page = Math.max(1, Integer.parseInt(args[2])); } catch (NumberFormatException ignored) {} }
            int perPage = 12;
            int pages = Math.max(1, (all.size() + perPage - 1) / perPage);
            page = Math.min(page, pages);
            sender.sendMessage(ChatColor.AQUA + "PiPacks Glyphs " + ChatColor.GRAY + "(" + all.size() + " total, page " + page + "/" + pages + ")");
            int start = (page - 1) * perPage;
            int end = Math.min(all.size(), start + perPage);
            for (int i = start; i < end; i++) {
                var g = all.get(i);
                sender.sendMessage(ChatColor.DARK_GRAY + "  • " + ChatColor.WHITE + g.codepoint() + ChatColor.RESET + " "
                        + ChatColor.YELLOW + g.id() + ChatColor.DARK_GRAY + " (" + g.unicodeEscape() + ") "
                        + ChatColor.GRAY + "%picore_glyph_" + g.id() + "%");
            }
            return true;
        }
        if (op.equals("export")) {
            if (args.length >= 3 && args[2].equalsIgnoreCase("itemsadder")) {
                String ns = args.length >= 4 ? args[3] : "";
                sender.sendMessage(ChatColor.GREEN + "[PiPacks] " + packs.exportItemsAdder(ns));
                return true;
            }
            sender.sendMessage(ChatColor.RED + "Usage: /picore packs export itemsadder [namespace]");
            return true;
        }
        Player target = args.length >= 3 ? Bukkit.getPlayerExact(args[2]) : null;
        if (target == null) {
            sender.sendMessage(ChatColor.RED + "Usage: /picore packs [list | build [push] | glyphs [page] | export itemsadder [ns] | reload | send <player> <owner:id> | unload <player> <owner:id> | status <player>]");
            return true;
        }
        if (op.equals("status")) {
            sender.sendMessage(ChatColor.AQUA + target.getName() + ChatColor.GRAY + " - multi-pack client: "
                    + (packs.supports(target) ? ChatColor.GREEN + "yes" : ChatColor.RED + "no (Bedrock or < 1.20.3)"));
            for (var pk : packs.packs()) {
                sender.sendMessage(ChatColor.DARK_GRAY + "  • " + ChatColor.YELLOW + pk.key() + ChatColor.GRAY + " " + packs.status(target, pk));
            }
            return true;
        }
        var pack = args.length >= 4 ? packs.get(args[3]) : null;
        if (pack == null) {
            sender.sendMessage(ChatColor.RED + "Unknown pack. /picore packs list");
            return true;
        }
        if (op.equals("send")) {
            sender.sendMessage(ChatColor.GRAY + "Sending " + pack.key() + " to " + target.getName() + "...");
            packs.load(target, pack, false).thenAccept(st -> sender.sendMessage(ChatColor.AQUA + pack.key() + ChatColor.GRAY + " -> "
                    + target.getName() + ": " + (st.ok() ? ChatColor.GREEN : ChatColor.RED) + st));
        } else if (op.equals("unload")) {
            packs.unload(target, pack);
            sender.sendMessage(ChatColor.GRAY + "Removed " + pack.key() + " from " + target.getName() + ".");
        } else {
            sender.sendMessage(ChatColor.RED + "Usage: /picore packs [list | send <player> <owner:id> | unload <player> <owner:id> | status <player>]");
        }
        return true;
    }

    /** Saved cinematics (plugins/PiCore/cinematics), or null when the cinematic module is off. */
    public org.illustro.picore.cinematic.CinematicLibrary getCinematics() { return cinemas; }

    /** Built-in /music library and playback controller, or null when disabled. */
    public org.illustro.picore.music.PiMusic getMusic() { return music; }
}
