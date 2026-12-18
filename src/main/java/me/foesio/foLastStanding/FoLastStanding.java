package me.foesio.foLastStanding;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import me.foesio.core.FoCoreContext;
import me.foesio.core.FoPluginCore;
import me.foesio.core.command.FoAdminCommand;
import me.foesio.core.command.FoAdminMessages;
import me.foesio.core.command.FoAdminSubcommand;
import me.foesio.core.config.FoConfigDefaults;
import me.foesio.core.message.FoMessageService;
import me.foesio.core.plugin.FoPluginIdentity;
import me.foesio.core.reload.FoReloadRegistry;
import me.foesio.core.sound.FoAdminSounds;
import me.foesio.core.sound.FoEditorSounds;
import me.foesio.core.sound.FoSoundService;
import me.foesio.core.update.UpdateNoticeService;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class FoLastStanding extends JavaPlugin {

    private FoCoreContext core;
    private FoSoundService sounds;
    private FoAdminSounds adminSounds;
    private FoEditorSounds editorSounds;
    private FoMessageService messages;
    private FoPluginIdentity identity;
    private UpdateNoticeService updates;
    private LastStandingDatabase database;
    private LastStandingKits kits;
    private LastStandingEventManager eventManager;
    private LastStandingEditor editor;
    private KitSelectionMenu kitMenu;

    @Override
    public void onEnable() {
        FoConfigDefaults.ensureDefaultConfig(this);
        EventSettings.ensureDefaults(this);

        core = FoPluginCore.create(this);
        core.warnIfNativeDialogsUnavailable();
        messages = FoMessageService.load(this);
        migrateMessageSprites();
        sounds = core.createSounds();
        adminSounds = FoAdminSounds.create(sounds);
        editorSounds = FoEditorSounds.create(sounds);
        identity = FoPluginIdentity.from(this);

        database = new LastStandingDatabase(this);
        try {
            database.open();
        } catch (Exception exception) {
            messages.sendConfigured(getServer().getConsoleSender(), "startup-database-error",
                    FoMessageService.placeholders("error", exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage()));
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        kits = new LastStandingKits(this);
        try {
            kits.reload();
        } catch (Exception exception) {
            messages.sendConfigured(getServer().getConsoleSender(), "startup-kits-error",
                    FoMessageService.placeholders("error", exception.getMessage() == null
                            ? exception.getClass().getSimpleName() : exception.getMessage()));
        }

        eventManager = new LastStandingEventManager(this, messages, database, kits, core.createDiscordWebhookService());
        kitMenu = new KitSelectionMenu(this, core, eventManager, kits, messages, sounds);
        try {
            kitMenu.start();
        } catch (Exception exception) {
            messages.sendConfigured(getServer().getConsoleSender(), "startup-kit-gui-error",
                    FoMessageService.placeholders("error", exception.getMessage() == null
                            ? exception.getClass().getSimpleName() : exception.getMessage()));
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        editor = new LastStandingEditor(this, core, messages, eventManager, kits, editorSounds);
        getServer().getPluginManager().registerEvents(new LastStandingListener(eventManager), this);
        getServer().getPluginManager().registerEvents(editor, this);
        registerPlayerCommand();

        updates = core.createUpdateNotices(messages, identity.modrinthProjectId(), adminSounds).start();
        FoAdminCommand adminCommand = FoAdminCommand.builder(this, messages)
                .identity(identity)
                .reloads(reloadRegistry())
                .updates(updates)
                .adminSounds(adminSounds)
                .editor(editor::open)
                .defaultExecutor(context -> {
                    messages.sendList(context.sender(), "admin-help", Map.of("label", context.label()));
                    messages.sendList(context.sender(), "blacklist-help", Map.of("label", context.label()));
                    return true;
                })
                .addSubcommand(FoAdminSubcommand.builder("arena", context -> {
                    if (context.subArg(0).equalsIgnoreCase("info")) {
                        eventManager.sendArenaInfo(context.sender());
                        return true;
                    }
                    if (context.subArg(0).equalsIgnoreCase("set")) {
                        if (!(context.sender() instanceof Player player)) {
                            messages.sendConfigured(context.sender(), "player-only");
                            return true;
                        }
                        eventManager.setArenaCenter(player);
                        return true;
                    }
                    return false;
                }).usage("arena <info|set>").tabCompleter(context -> List.of("info", "set")).build())
                .addSubcommand("setreturn", context -> {
                    if (!(context.sender() instanceof Player player)) {
                        messages.sendConfigured(context.sender(), "player-only");
                        return true;
                    }
                    eventManager.setReturnPoint(player);
                    return true;
                })
                .addSubcommand("start", context -> {
                    eventManager.startManual(context.sender());
                    return true;
                })
                .addSubcommand("stop", context -> {
                    if (!eventManager.isActive() && !eventManager.isRegistrationOpen()) {
                        messages.sendConfigured(context.sender(), "event-admin-no-active");
                    } else {
                        eventManager.stop(true);
                    }
                    return true;
                })
                .addSubcommand("status", context -> {
                    eventManager.sendStatus(context.sender());
                    return true;
                })
                .adminMessages(adminMessages())
                .register();
        PluginCommand adminPluginCommand = getCommand("folaststandingadmin");
        if (adminPluginCommand != null) {
            LastStandingBlacklistCommand blacklistCommand = new LastStandingBlacklistCommand(
                    adminCommand, messages, eventManager, adminSounds);
            adminPluginCommand.setExecutor(blacklistCommand);
            adminPluginCommand.setTabCompleter(blacklistCommand);
        }

        eventManager.start();
        for (Player player : getServer().getOnlinePlayers()) {
            eventManager.restoreAfterJoin(player);
        }
        messages.info("startup-enabled", "{prefix}{good}Enabled.");
    }

    @Override
    public void onDisable() {
        if (kitMenu != null) {
            kitMenu.close();
            kitMenu = null;
        }
        if (eventManager != null) {
            eventManager.shutdown();
            eventManager = null;
        } else if (database != null) {
            database.close();
        }
        if (core != null) {
            core.close();
            core = null;
        }
    }

    private void registerPlayerCommand() {
        LastStandingCommand executor = new LastStandingCommand(messages, eventManager, kitMenu);
        registerPlayerCommand("laststanding", executor);
    }

    private void registerPlayerCommand(String name, LastStandingCommand executor) {
        PluginCommand command = getCommand(name);
        if (command == null) {
            messages.sendConfigured(getServer().getConsoleSender(), "startup-command-missing",
                    FoMessageService.placeholders("command", name));
            return;
        }
        command.setExecutor(executor);
        command.setTabCompleter(executor);
    }

    private FoReloadRegistry reloadRegistry() {
        return FoReloadRegistry.create()
                .addConfig(this)
                .add("config defaults", () -> EventSettings.ensureDefaults(this))
                .addMessages(messages)
                .add("sounds", sounds::reload)
                .add("kit GUIs", kitMenu::reload)
                .add("pending inventories", () -> {
                    for (Player player : getServer().getOnlinePlayers()) {
                        eventManager.restoreAfterJoin(player);
                    }
                })
                .add("kits", kits::reload)
                .add("event settings", eventManager::reloadSettings);
    }

    private void migrateMessageSprites() {
        messages.migrateToVersion(core.migrations(), 2, config -> {
            boolean changed = false;
            String prefix = config.getString("tokens.prefix", "");
            if (prefix.contains(":crossed_swords:")) {
                config.set("tokens.prefix", prefix.replace(":crossed_swords:", ":iron_chestplate:"));
                changed = true;
            } else {
                changed |= FoMessageService.addMissingToken(config, "tokens.prefix", ":iron_chestplate:", null);
            }

            String[][] chatSprites = {
                    {"startup-disabled", ":red_dye:"},
                    {"startup-database-error", ":redstone:"},
                    {"startup-world-missing", ":compass:"},
                    {"startup-command-missing", ":paper:"},
                    {"no-permission", ":barrier:"},
                    {"player-only", ":paper:"},
                    {"admin-usage", ":paper:"},
                    {"admin-command-missing", ":paper:"},
                    {"admin-command-failed", ":redstone:"},
                    {"admin-reload-success", ":lime_dye:"},
                    {"admin-reload-failed", ":redstone:"},
                    {"queue-joined", ":name_tag:"},
                    {"queue-left", ":barrier:"},
                    {"queue-already-joined", ":name_tag:"},
                    {"queue-not-joined", ":name_tag:"},
                    {"queue-closed", ":clock:"},
                    {"queue-full", ":chest:"},
                    {"queue-active", ":iron_sword:"},
                    {"queue-not-enough", ":redstone:"},
                    {"queue-not-enough-player", ":redstone:"},
                    {"queue-arena-not-set", ":compass:"},
                    {"queue-world-error", ":compass:"},
                    {"queue-arena-error", ":target:"},
                    {"queue-return-not-set", ":compass:"},
                    {"queue-return-world-error", ":compass:"},
                    {"event-teleport-failed", ":ender_pearl:"},
                    {"event-queued", ":name_tag:"},
                    {"event-started", ":iron_sword:"},
                    {"event-blocked-command", ":barrier:"},
                    {"event-cannot-leave", ":barrier:"},
                    {"event-eliminated", ":red_dye:"},
                    {"event-rollback-limit", ":barrier:"},
                    {"event-no-winner", ":redstone:"},
                    {"event-reward-failed", ":redstone:"},
                    {"event-status", ":clock:"},
                    {"event-admin-started", ":iron_sword:"},
                    {"event-admin-registration-opened", ":clock:"},
                    {"event-admin-registration-open", ":clock:"},
                    {"event-admin-stopped", ":recovery_compass:"},
                    {"event-admin-no-active", ":redstone:"},
                    {"event-admin-arena", ":compass:"},
                    {"event-admin-return-set", ":compass:"},
                    {"editor-opened", ":writable_book:"},
                    {"editor-saved", ":lime_dye:"},
                    {"editor-invalid", ":red_dye:"},
                    {"editor-entry-added", ":paper:"},
                    {"editor-entry-removed", ":lava_bucket:"},
                    {"editor-entry-exists", ":redstone:"},
                    {"editor-entry-missing", ":redstone:"},
                    {"editor-prompt-command", ":paper:"},
                    {"editor-prompt-reward", ":anvil:"},
                    {"podium.header", ":golden_helmet:"},
                    {"podium.first", ":gold_block:"},
                    {"podium.second", ":iron_block:"},
                    {"podium.third", ":copper_block:"}
            };
            for (String[] sprite : chatSprites) {
                changed |= FoMessageService.addMissingToken(config, sprite[0], sprite[1]);
            }
            changed |= addMissingListToken(config, "admin-help", 0, ":writable_book:");
            changed |= addMissingListToken(config, "admin-help", 1, ":compass:");
            changed |= addMissingListToken(config, "admin-help", 2, ":target:");
            changed |= addMissingListToken(config, "admin-help", 3, ":iron_sword:");
            changed |= addMissingListToken(config, "admin-help", 4, ":recovery_compass:");
            changed |= addMissingListToken(config, "admin-help", 5, ":clock:");
            changed |= addMissingListToken(config, "admin-help", 6, ":lime_dye:");
            changed |= addMissingListToken(config, "admin-help", 7, ":map:");
            changed |= addMissingListToken(config, "queue-help", 0, ":name_tag:");
            changed |= addMissingListToken(config, "queue-help", 1, ":barrier:");
            changed |= addMissingListToken(config, "queue-help", 2, ":clock:");
            changed |= addMissingListToken(config, "queue-status", 0, ":iron_chestplate:");
            changed |= addMissingListToken(config, "queue-status", 1, ":clock:");
            changed |= addMissingListToken(config, "queue-status", 2, ":name_tag:");
            changed |= addMissingListToken(config, "queue-status", 3, ":clock:");

            String[][] titleSprites = {
                    {"title.fifteen.title", ":clock:"},
                    {"title.five.title", ":clock:"},
                    {"title.one.title", ":clock:"},
                    {"title.start.title", ":iron_sword:"},
                    {"title.final.title", ":compass:"},
                    {"title.winner.title", ":golden_helmet:"}
            };
            for (String[] sprite : titleSprites) {
                changed |= FoMessageService.addMissingToken(config, sprite[0], sprite[1], null);
            }
            return changed;
        });
        messages.migrateToVersion(core.migrations(), 3, config -> {
            boolean changed = false;
            changed |= replaceKnownTitleDefault(config, "title.fifteen.title", "{theme}:clock: {white}DAILY LAST ONE STANDING",
                    ":clock: DAILY LAST ONE STANDING", ":clock: ⚔️ DAILY LAST ONE STANDING");
            changed |= replaceKnownTitleDefault(config, "title.fifteen.subtitle", "{muted}Starts in {theme}{remaining}{muted} • {white}/laststanding join",
                    "Starts in {remaining} • /laststanding join");
            changed |= replaceKnownTitleDefault(config, "title.five.title", "{theme}:clock: {white}DAILY LAST ONE STANDING",
                    ":clock: DAILY LAST ONE STANDING", ":clock: ⚔️ DAILY LAST ONE STANDING");
            changed |= replaceKnownTitleDefault(config, "title.five.subtitle", "{bad}STARTS IN 5 MINUTES! {muted}• Solo play only",
                    "STARTS IN 5 MINUTES! • Solo play only");
            changed |= replaceKnownTitleDefault(config, "title.one.title", "{theme}:clock: {white}DAILY LAST ONE STANDING",
                    ":clock: DAILY LAST ONE STANDING", ":clock: ⚔️ DAILY LAST ONE STANDING");
            changed |= replaceKnownTitleDefault(config, "title.one.subtitle", "{bad}STARTS IN 1 MINUTE! {muted}• Get ready",
                    "STARTS IN 1 MINUTE! • Get ready");
            changed |= replaceKnownTitleDefault(config, "title.start.title", "{good}:iron_sword: {white}THE DAILY LAST ONE STANDING HAS BEGUN!",
                    ":iron_sword: THE DAILY LAST ONE STANDING HAS BEGUN!", ":iron_sword: 🔥 THE DAILY LAST ONE STANDING HAS BEGUN! 🔥");
            changed |= replaceKnownTitleDefault(config, "title.start.subtitle", "{muted}Solo play only {theme}• {white}Last player alive wins",
                    "Solo play only • Last player alive wins");
            changed |= replaceKnownTitleDefault(config, "title.final.title", "{theme}:compass: {white}FINAL CIRCLE",
                    ":compass: FINAL CIRCLE", ":compass: 🏆 FINAL CIRCLE");
            changed |= replaceKnownTitleDefault(config, "title.final.subtitle", "{muted}The border is now {theme}{final_size}x{final_size}",
                    "The border is now {final_size}x{final_size}");
            changed |= replaceKnownTitleDefault(config, "title.winner.title", "{theme}:golden_helmet: {white}DAILY CHAMPIONS",
                    ":golden_helmet: DAILY CHAMPIONS", ":golden_helmet: 🏆 DAILY CHAMPIONS");
            changed |= replaceKnownTitleDefault(config, "title.winner.subtitle", "{good}{winner} {white}wins!",
                    "{winner} wins!");
            return changed;
        });
        messages.migrateToVersion(core.migrations(), 4, config -> {
            if (!"/laststanding join".equals(config.getString("discord.join-instruction"))) {
                return true;
            }
            config.set("discord.join-instruction", "Run `/laststanding join` in-game to join.");
            return true;
        });
    }

    private boolean replaceKnownTitleDefault(org.bukkit.configuration.file.FileConfiguration config, String path,
                                              String replacement, String... previousValues) {
        String current = config.getString(path);
        if (current == null) {
            return false;
        }
        for (String previous : previousValues) {
            if (previous.equals(current)) {
                config.set(path, replacement);
                return true;
            }
        }
        return false;
    }

    private boolean addMissingListToken(org.bukkit.configuration.file.FileConfiguration config, String path, int index, String token) {
        if (!config.isList(path)) {
            return false;
        }
        List<String> entries = new ArrayList<>(config.getStringList(path));
        if (index < 0 || index >= entries.size()) {
            return false;
        }
        String current = entries.get(index);
        if (current == null || current.isBlank() || current.contains(token)) {
            return false;
        }
        int prefixEnd = current.indexOf("{prefix}");
        String updated = prefixEnd < 0
                ? token + " " + current
                : current.substring(0, prefixEnd + "{prefix}".length()) + token
                        + (current.substring(prefixEnd + "{prefix}".length()).startsWith(" ") ? "" : " ")
                        + current.substring(prefixEnd + "{prefix}".length());
        entries.set(index, updated);
        config.set(path, entries);
        return true;
    }

    private FoAdminMessages adminMessages() {
        return FoAdminMessages.builder()
                .generalNoPermission("no-permission", "{prefix}{bad}You do not have permission.")
                .generalPlayerOnly("player-only", "{prefix}{bad}Only players can use this.")
                .usage("admin-usage", "{prefix}{muted}Usage: {theme}/{label} {usage}")
                .commandMissing("admin-command-missing", "{prefix}{bad}Admin command missing from plugin.yml: {theme}{command}")
                .commandFailed("admin-command-failed", "{prefix}{bad}Command failed. {muted}{error}")
                .reloadSuccess("admin-reload-success", "{prefix}{good}Reloaded config, messages, sounds, and event settings.")
                .reloadFailed("admin-reload-failed", "{prefix}{bad}Reload failed at {theme}{step}{bad}. {muted}{error}")
                .build();
    }

    public FoEditorSounds getEditorSounds() {
        return editorSounds;
    }
}
