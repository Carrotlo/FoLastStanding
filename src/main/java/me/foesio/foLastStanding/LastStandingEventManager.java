package me.foesio.foLastStanding;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadLocalRandom;
import me.foesio.core.discord.DiscordWebhookEmbed;
import me.foesio.core.discord.DiscordWebhookMessage;
import me.foesio.core.message.FoMessageService;
import me.foesio.core.text.FoText;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

public final class LastStandingEventManager {

    private static final DateTimeFormatter NEXT_START_FORMAT = DateTimeFormatter.ofPattern("EEE HH:mm z", Locale.ENGLISH);
    private static final int ROLLBACK_BLOCKS_PER_TICK = 200;
    private static final int MANUAL_REGISTRATION_MINUTES = 5;
    private static final int[] GRACE_COUNTDOWN_MARKERS = {20, 10, 5};

    private final JavaPlugin plugin;
    private final FoMessageService messages;
    private final RegistrationBossBar registrationBossBar;
    private final LastStandingDatabase database;
    private final LastStandingKits kits;
    private final me.foesio.core.discord.DiscordWebhookService discord;
    private final Set<UUID> queue = new LinkedHashSet<>();
    private final Map<UUID, String> selectedKits = new LinkedHashMap<>();
    private final Map<UUID, Participant> participants = new LinkedHashMap<>();
    private final Map<UUID, PlayerReturnState> returnStates = new LinkedHashMap<>();
    private final Map<UUID, PlayerReturnState> pendingRespawnStates = new LinkedHashMap<>();
    private final Map<UUID, PlayerReturnState> pendingEntryRestores = new LinkedHashMap<>();
    private final Map<UUID, String> forcedDeathReasons = new LinkedHashMap<>();
    private final List<UUID> eliminationOrder = new ArrayList<>();
    private final Map<BlockKey, BlockState> blockSnapshots = new LinkedHashMap<>();
    private final Set<UUID> internalTeleports = new LinkedHashSet<>();
    private final Set<UUID> initialItemEntities = new LinkedHashSet<>();
    private final Set<UUID> rollbackLimitNotified = new LinkedHashSet<>();

    private EventSettings settings;
    private BukkitTask tickTask;
    private BukkitTask cleanupTask;
    private List<BlockState> pendingBlockRestores = List.of();
    private int pendingBlockRestoreIndex;
    private EventPhase phase = EventPhase.IDLE;
    private LocalDate scheduledDate;
    private LocalDate handledDate;
    private boolean scheduledRun;
    private ZonedDateTime eventStart;
    private Instant collapseStarted;
    private World activeWorld;
    private Location activeReturnPoint;
    private double activeArenaCenterX;
    private double activeArenaCenterZ;
    private double activeArenaRadius;
    private Duration activeGracePeriod;
    private Duration activeCollapseAfter;
    private double activeFinalBorderSize;
    private double activeShrinkSpeed;
    private boolean activeRollback;
    private InventoryMode activeInventoryMode = InventoryMode.OWN_INVENTORY;
    private int activeRollbackMaxBlocks;
    private BorderSnapshot borderSnapshot;
    private boolean oldPvp;
    private long databaseEventId;
    private boolean sentFiveMinute;
    private boolean sentOneMinute;
    private Instant graceEndsAt;
    private final Set<Integer> sentGraceCountdowns = new LinkedHashSet<>();
    private boolean shuttingDown;
    private boolean ending;

    public LastStandingEventManager(JavaPlugin plugin, FoMessageService messages,
                                    LastStandingDatabase database,
                                    LastStandingKits kits,
                                    me.foesio.core.discord.DiscordWebhookService discord) {
        this.plugin = plugin;
        this.messages = messages;
        this.registrationBossBar = new RegistrationBossBar(messages);
        this.database = database;
        this.kits = kits;
        this.discord = discord;
        this.settings = EventSettings.load(plugin.getConfig());
    }

    public void start() {
        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    public void reloadSettings() {
        settings = EventSettings.load(plugin.getConfig());
        removeBlacklistedQueuedPlayers();
        if (phase == EventPhase.REGISTRATION) {
            updateRegistrationBossBar(remainingRegistrationSeconds(ZonedDateTime.now(settings.timezone())));
        } else {
            registrationBossBar.hideAll();
        }
    }

    private void removeBlacklistedQueuedPlayers() {
        queue.removeIf(uuid -> {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null || !settings.isBlacklisted(player.getName())) {
                return false;
            }
            selectedKits.remove(uuid);
            messages.sendConfigured(player, "queue-blacklisted");
            return true;
        });
    }

    public void shutdown() {
        shuttingDown = true;
        registrationBossBar.hideAll();
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        if (phase == EventPhase.CLEANUP) {
            finishPendingCleanupImmediately();
        } else if (phase == EventPhase.REGISTRATION) {
            clearQueue();
            phase = EventPhase.IDLE;
        } else if (isActive()) {
            stop(false);
        }
        database.close();
    }

    public EventPhase phase() {
        return phase;
    }

    public EventSettings settings() {
        return settings;
    }

    public boolean addBlacklistedPlayer(String playerName) {
        String name = playerName == null ? "" : playerName.trim();
        if (name.isBlank() || settings.isBlacklisted(name)) {
            return false;
        }
        List<String> names = new ArrayList<>(settings.blacklistedPlayers());
        names.add(name);
        saveBlacklist(names);
        return true;
    }

    public boolean removeBlacklistedPlayer(String playerName) {
        String name = playerName == null ? "" : playerName.trim();
        List<String> names = new ArrayList<>(settings.blacklistedPlayers());
        if (name.isBlank() || !names.removeIf(entry -> entry.equalsIgnoreCase(name))) {
            return false;
        }
        saveBlacklist(names);
        return true;
    }

    private void saveBlacklist(List<String> names) {
        plugin.getConfig().set("players.blacklist", names);
        plugin.saveConfig();
        plugin.reloadConfig();
        reloadSettings();
    }

    public void sendBlockedCommand(Player player) {
        messages.sendConfigured(player, "event-blocked-command");
    }

    public boolean isActive() {
        return phase == EventPhase.GRACE_PERIOD || phase == EventPhase.OPEN_BATTLE
                || phase == EventPhase.COLLAPSE || phase == EventPhase.FINAL_CIRCLE;
    }

    public boolean isGracePeriod() {
        return phase == EventPhase.GRACE_PERIOD;
    }

    public boolean canBuildDuringEvent() {
        return isActive() && !isGracePeriod() && settings.buildingEnabled();
    }

    public boolean isCleaningUp() {
        return phase == EventPhase.CLEANUP;
    }

    public boolean isRegistrationOpen() {
        return phase == EventPhase.REGISTRATION;
    }

    public int queueSize() {
        return queue.size();
    }

    public int aliveCount() {
        return (int) participants.values().stream().filter(participant -> !participant.eliminated).count();
    }

    public boolean isParticipant(UUID uuid) {
        Participant participant = participants.get(uuid);
        return isActive() && participant != null && !participant.eliminated;
    }

    public boolean isInternalTeleport(UUID uuid) {
        return internalTeleports.contains(uuid);
    }

    public void restoreAfterRespawn(Player player) {
        UUID uuid = player.getUniqueId();
        PlayerReturnState state = pendingRespawnStates.remove(uuid);
        if (state == null && !hasPendingKitWork(uuid)) {
            return;
        }
        pendingEntryRestores.remove(uuid);
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && !player.isDead()) {
                if (state == null) {
                    restoreOriginalInventory(player);
                } else {
                    restorePlayerState(player, state);
                }
                player.setGlowing(false);
            } else if (state != null) {
                pendingRespawnStates.put(uuid, state);
            }
        });
    }

    public void restoreAfterJoin(Player player) {
        UUID uuid = player.getUniqueId();
        PlayerReturnState state = pendingEntryRestores.remove(uuid);
        if (state == null && !pendingRespawnStates.containsKey(uuid) && !hasPendingKitWork(uuid)) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            PlayerReturnState respawnState = pendingRespawnStates.get(uuid);
            if (respawnState != null) {
                if (player.isOnline() && !player.isDead()) {
                    pendingRespawnStates.remove(uuid);
                    restorePlayerState(player, respawnState);
                    player.setGlowing(false);
                }
            } else if (state == null) {
                if (player.isOnline() && !player.isDead()) {
                    restoreOriginalInventory(player);
                }
                return;
            } else if (!player.isOnline()) {
                pendingEntryRestores.put(uuid, state);
            } else if (player.isDead()) {
                pendingRespawnStates.put(uuid, state);
            } else {
                if (isAtLocation(player.getLocation(), state.location())) {
                    restorePlayerState(player, state);
                    player.setGlowing(false);
                } else {
                    returnPlayer(player, state, state.location());
                }
            }
        });
    }

    public boolean isInsideArena(Location location) {
        if (location == null || activeWorld == null || location.getWorld() == null
                || !location.getWorld().getUID().equals(activeWorld.getUID())) {
            return false;
        }
        double centerX = activeWorld == null ? settings.centerX() : activeArenaCenterX;
        double centerZ = activeWorld == null ? settings.centerZ() : activeArenaCenterZ;
        double radius = activeWorld == null ? settings.radius() : activeArenaRadius;
        double dx = Math.abs(location.getX() - centerX);
        double dz = Math.abs(location.getZ() - centerZ);
        return Math.max(dx, dz) <= radius;
    }

    public boolean snapshotBlock(Block block) {
        if (!isActive() || !activeRollback || !isInsideArena(block.getLocation())) {
            return true;
        }
        BlockKey key = new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        if (blockSnapshots.containsKey(key)) {
            return true;
        }
        if (blockSnapshots.size() >= activeRollbackMaxBlocks) {
            return false;
        }
        blockSnapshots.put(key, block.getState());
        return true;
    }

    public boolean snapshotState(BlockState state) {
        if (state == null || !isActive() || !activeRollback || !isInsideArena(state.getLocation())) {
            return true;
        }
        Block block = state.getBlock();
        BlockKey key = new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        if (blockSnapshots.containsKey(key)) {
            return true;
        }
        if (blockSnapshots.size() >= activeRollbackMaxBlocks) {
            return false;
        }
        blockSnapshots.put(key, state);
        return true;
    }

    public boolean canSnapshotBlocks(Collection<Block> blocks) {
        if (!isActive() || !activeRollback) {
            return true;
        }
        Set<BlockKey> newSnapshots = new LinkedHashSet<>();
        for (Block block : blocks) {
            if (!isInsideArena(block.getLocation())) {
                continue;
            }
            BlockKey key = new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
            if (!blockSnapshots.containsKey(key)) {
                newSnapshots.add(key);
            }
        }
        return blockSnapshots.size() + newSnapshots.size() <= activeRollbackMaxBlocks;
    }

    public boolean canSnapshotStates(Collection<? extends BlockState> states) {
        if (!isActive() || !activeRollback) {
            return true;
        }
        Set<BlockKey> newSnapshots = new LinkedHashSet<>();
        for (BlockState state : states) {
            if (state == null || !isInsideArena(state.getLocation())) {
                continue;
            }
            Block block = state.getBlock();
            BlockKey key = new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
            if (!blockSnapshots.containsKey(key)) {
                newSnapshots.add(key);
            }
        }
        return blockSnapshots.size() + newSnapshots.size() <= activeRollbackMaxBlocks;
    }

    public void sendRollbackLimit(Player player) {
        if (rollbackLimitNotified.add(player.getUniqueId())) {
            messages.sendConfigured(player, "event-rollback-limit");
        }
    }

    public boolean join(Player player) {
        if (hasPendingKitWork(player.getUniqueId())) {
            restoreOriginalInventory(player);
            if (hasPendingKitWork(player.getUniqueId())) {
                messages.sendConfigured(player, "event-kit-restore-pending");
                return false;
            }
        }
        if (settings.isBlacklisted(player.getName())) {
            messages.sendConfigured(player, "queue-blacklisted");
            return false;
        }
        if (!isRegistrationOpen()) {
            messages.sendConfigured(player, "queue-closed", FoMessageService.placeholders("next_start", nextStartText()));
            return false;
        }
        if (settings.inventoryMode() == InventoryMode.RANDOM_KIT && kits.usable().isEmpty()) {
            messages.sendConfigured(player, "queue-kits-unavailable");
            return false;
        }
        if (queue.contains(player.getUniqueId())) {
            if (settings.inventoryMode() == InventoryMode.RANDOM_KIT) {
                return true;
            }
            messages.sendConfigured(player, "queue-already-joined");
            return false;
        }
        if (queue.size() >= settings.maximumPlayers()) {
            messages.sendConfigured(player, "queue-full", FoMessageService.placeholders("maximum", String.valueOf(settings.maximumPlayers())));
            return false;
        }
        queue.add(player.getUniqueId());
        messages.sendConfigured(player, "queue-joined", FoMessageService.placeholders(
                "players", String.valueOf(queue.size()),
                "maximum", String.valueOf(settings.maximumPlayers())));
        return settings.inventoryMode() == InventoryMode.RANDOM_KIT;
    }

    public boolean isQueued(UUID uuid) {
        return isRegistrationOpen() && queue.contains(uuid);
    }

    public String selectedKit(UUID uuid) {
        return selectedKits.get(uuid);
    }

    public boolean selectKit(Player player, String name) {
        if (!isQueued(player.getUniqueId()) || settings.inventoryMode() != InventoryMode.RANDOM_KIT) {
            return false;
        }
        for (LastStandingKits.Kit kit : kits.usable()) {
            if (kit.name().equalsIgnoreCase(name)) {
                selectedKits.put(player.getUniqueId(), kit.name());
                return true;
            }
        }
        return false;
    }

    private void clearQueue() {
        queue.clear();
        selectedKits.clear();
    }

    public void leave(Player player) {
        UUID uuid = player.getUniqueId();
        if (isActive() && isParticipant(uuid)) {
            messages.sendConfigured(player, "event-cannot-leave");
            return;
        }
        if (queue.remove(uuid)) {
            selectedKits.remove(uuid);
            messages.sendConfigured(player, "queue-left");
            return;
        }
        messages.sendConfigured(player, "queue-not-joined");
    }

    public void sendStatus(org.bukkit.command.CommandSender sender) {
        messages.sendList(sender, "queue-status", List.of("{prefix}Status unavailable."), FoMessageService.placeholders(
                "status", displayPhase(),
                "players", String.valueOf(queue.size()),
                "maximum", String.valueOf(settings.maximumPlayers()),
                "next_start", nextStartText()));
        if (sender instanceof Player player && isActive()) {
            messages.sendConfigured(player, "event-status", FoMessageService.placeholders(
                    "phase", displayPhase(),
                    "alive", String.valueOf(aliveCount()),
                    "queued", String.valueOf(queue.size())));
        }
    }

    public void sendArenaInfo(org.bukkit.command.CommandSender sender) {
        World world = settings.arenaConfigured() ? Bukkit.getWorld(settings.worldName()) : null;
        messages.sendConfigured(sender, "event-admin-arena", FoMessageService.placeholders(
                "world", settings.arenaConfigured() ? settings.worldName() : "Not set",
                "center", settings.arenaConfigured()
                        ? String.format(Locale.ROOT, "%.1f, %.1f, %.1f", settings.centerX(), settings.centerY(), settings.centerZ())
                        : "Not set",
                "radius", String.valueOf(settings.radius()),
                "loaded", String.valueOf(world != null)));
    }

    public void setArenaCenter(Player player) {
        plugin.getConfig().set("arena.world", player.getWorld().getName());
        plugin.getConfig().set("arena.center.x", player.getLocation().getX());
        plugin.getConfig().set("arena.center.y", player.getLocation().getY());
        plugin.getConfig().set("arena.center.z", player.getLocation().getZ());
        plugin.saveConfig();
        plugin.reloadConfig();
        reloadSettings();
        messages.sendConfigured(player, "editor-saved", FoMessageService.placeholders("setting", "arena center"));
    }

    public void setReturnPoint(Player player) {
        Location location = player.getLocation();
        plugin.getConfig().set("return-point.world", location.getWorld().getName());
        plugin.getConfig().set("return-point.x", location.getX());
        plugin.getConfig().set("return-point.y", location.getY());
        plugin.getConfig().set("return-point.z", location.getZ());
        plugin.getConfig().set("return-point.yaw", location.getYaw());
        plugin.getConfig().set("return-point.pitch", location.getPitch());
        plugin.saveConfig();
        plugin.reloadConfig();
        reloadSettings();
        if (isActive()) {
            activeReturnPoint = location.clone();
        }
        messages.sendConfigured(player, "event-admin-return-set");
    }

    public String nextStartText() {
        ZonedDateTime now = ZonedDateTime.now(settings.timezone());
        ZonedDateTime today = now.withHour(settings.startTime().getHour())
                .withMinute(settings.startTime().getMinute()).withSecond(0).withNano(0);
        if (today.isBefore(now) || today.isEqual(now)) {
            today = today.plusDays(1);
        }
        return today.format(NEXT_START_FORMAT);
    }

    public void startManual(org.bukkit.command.CommandSender sender) {
        if (isActive() || isCleaningUp()) {
            messages.sendConfigured(sender, "queue-active");
            return;
        }
        if (phase == EventPhase.REGISTRATION) {
            long seconds = eventStart == null ? 0L : Math.max(0L, Duration.between(
                    ZonedDateTime.now(settings.timezone()), eventStart).getSeconds());
            messages.sendConfigured(sender, "event-admin-registration-open", FoMessageService.placeholders(
                    "remaining", displayMinutes(seconds)));
            return;
        }

        scheduledRun = false;
        scheduledDate = LocalDate.now(settings.timezone());
        eventStart = ZonedDateTime.now(settings.timezone()).plusMinutes(MANUAL_REGISTRATION_MINUTES);
        phase = EventPhase.REGISTRATION;
        sentFiveMinute = false;
        sentOneMinute = false;
        updateRegistrationBossBar(300);
        announceFiveMinute();
        messages.sendConfigured(sender, "event-admin-registration-opened", FoMessageService.placeholders(
                "remaining", displayMinutes(MANUAL_REGISTRATION_MINUTES * 60L)));
    }

    public void stop(boolean announce) {
        if (phase == EventPhase.REGISTRATION) {
            registrationBossBar.hideAll();
            clearQueue();
            if (scheduledRun) {
                handledDate = scheduledDate;
            }
            scheduledRun = false;
            eventStart = null;
            phase = EventPhase.IDLE;
            return;
        }
        if (!isActive()) {
            return;
        }
        if (ending) {
            return;
        }
        ending = true;
        if (databaseEventId > 0) {
            try {
                database.finishRun(databaseEventId, "CANCELLED", null, "");
            } catch (Exception exception) {
                plugin.getLogger().warning("Could not save cancelled event: " + exception.getMessage());
            }
        }
        for (UUID uuid : new ArrayList<>(participants.keySet())) {
            Participant participant = participants.get(uuid);
            Player player = Bukkit.getPlayer(uuid);
            if (participant != null && !participant.eliminated && player != null) {
                returnPlayer(player, returnStates.get(uuid), activeReturnPoint);
            }
        }
        if (shuttingDown) {
            cleanupArenaImmediately();
            resetState();
        } else {
            beginBatchedCleanup(() -> {
                resetState();
                if (announce) {
                    messages.sendConfigured(Bukkit.getConsoleSender(), "event-admin-stopped");
                }
            });
        }
    }

    public void handleDeath(Player player) {
        UUID uuid = player.getUniqueId();
        if (!isParticipant(uuid)) {
            return;
        }
        PlayerReturnState state = returnStates.get(uuid);
        eliminate(player, forcedDeathReasons.getOrDefault(uuid, "death"));
        if (state != null) {
            pendingRespawnStates.put(uuid, state);
        }
    }

    public void handleQuit(Player player) {
        UUID uuid = player.getUniqueId();
        registrationBossBar.hide(player);
        if (queue.remove(uuid)) {
            selectedKits.remove(uuid);
            PlayerReturnState state = returnStates.get(uuid);
            if (phase == EventPhase.REGISTRATION && state != null) {
                pendingEntryRestores.put(uuid, state);
            }
            return;
        }
        if (shuttingDown || !isParticipant(uuid)) {
            return;
        }
        player.setGlowing(false);
        PlayerReturnState state = returnStates.get(uuid);
        forcedDeathReasons.put(uuid, "disconnect");
        try {
            if (player.getHealth() > 0.0) {
                player.setHealth(0.0);
            }
        } finally {
            forcedDeathReasons.remove(uuid);
        }
        if (isParticipant(uuid)) {
            // Keep the combat-log penalty even if another plugin prevents the death event.
            if (activeInventoryMode == InventoryMode.RANDOM_KIT) {
                clearTemporaryInventory(player);
            } else {
                dropAndClearInventory(player);
            }
            eliminate(player, "disconnect");
            if (state != null) {
                pendingRespawnStates.put(uuid, state);
            }
        }
    }

    private void tick() {
        if (shuttingDown) {
            return;
        }
        ZonedDateTime now = ZonedDateTime.now(settings.timezone());
        if (phase == EventPhase.IDLE) {
            openScheduledRegistration(now);
            return;
        }
        if (phase == EventPhase.REGISTRATION) {
            tickRegistration(now);
            return;
        }
        if (isActive()) {
            ensureParticipantsGlowing();
        }
        if (phase == EventPhase.GRACE_PERIOD) {
            tickGracePeriod(now);
            checkWinner();
            return;
        }
        if (phase == EventPhase.OPEN_BATTLE && eventStart != null && activeCollapseAfter != null
                && !now.isBefore(eventStart.plus(activeCollapseAfter))) {
            beginCollapse();
        } else if (phase == EventPhase.COLLAPSE && collapseStarted != null && activeWorld != null
                && activeWorld.getWorldBorder().getSize() <= activeFinalBorderSize + 0.5) {
            phase = EventPhase.FINAL_CIRCLE;
            sendTitle("title.final", settings.startAudience(), Map.of(
                    "final_size", displayNumber(activeFinalBorderSize)));
        }
        checkWinner();
    }

    private void ensureParticipantsGlowing() {
        for (Participant participant : participants.values()) {
            if (participant.eliminated) {
                continue;
            }
            Player player = Bukkit.getPlayer(participant.uuid);
            if (player != null && player.isOnline() && !player.isGlowing()) {
                player.setGlowing(true);
            }
        }
    }

    private void openScheduledRegistration(ZonedDateTime now) {
        if (!settings.enabled()) {
            return;
        }
        LocalDate today = now.toLocalDate();
        ZonedDateTime todayStart = today.atTime(settings.startTime()).atZone(settings.timezone());
        if (!now.isBefore(todayStart) && (handledDate == null || !handledDate.equals(today))) {
            handledDate = today;
        }
        for (int daysAhead = 0; daysAhead <= 1; daysAhead++) {
            LocalDate date = today.plusDays(daysAhead);
            if (handledDate != null && handledDate.equals(date)) {
                continue;
            }
            ZonedDateTime start = date.atTime(settings.startTime()).atZone(settings.timezone());
            ZonedDateTime registration = start.minusMinutes(settings.registrationMinutes());
            if (now.isBefore(registration) || !now.isBefore(start)) {
                continue;
            }
            scheduledDate = date;
            scheduledRun = true;
            eventStart = start;
            phase = EventPhase.REGISTRATION;
            long seconds = remainingRegistrationSeconds(now);
            sentFiveMinute = false;
            sentOneMinute = false;
            updateRegistrationBossBar(remainingRegistrationSeconds(now));
            if (seconds <= 60) {
                announceOneMinute();
            } else if (seconds <= 300) {
                announceFiveMinute();
            } else {
                Map<String, String> placeholders = FoMessageService.placeholders(
                        "remaining", displayMinutes(seconds));
                sendTitle("title.fifteen", settings.registrationAudience(), placeholders);
                sendToAudience(settings.registrationAudience(), "announcement.fifteen", placeholders);
                sendDiscord("daily-last-standing-15m", "discord.embed.fifteen", placeholders);
            }
            return;
        }
    }

    private void tickRegistration(ZonedDateTime now) {
        if (eventStart == null) {
            registrationBossBar.hideAll();
            phase = EventPhase.IDLE;
            return;
        }
        if (!now.isBefore(eventStart)) {
            registrationBossBar.hideAll();
            beginEvent();
            return;
        }
        long seconds = remainingRegistrationSeconds(now);
        updateRegistrationBossBar(seconds);
        if (!sentOneMinute && seconds <= 60) {
            announceOneMinute();
        } else if (!sentFiveMinute && seconds <= 300) {
            announceFiveMinute();
        }
    }

    private void announceFiveMinute() {
        sentFiveMinute = true;
        sendTitle("title.five", settings.fiveMinuteAudience(), Map.of());
        sendToAudience(settings.fiveMinuteAudience(), "announcement.five", Map.of());
        sendDiscord("daily-last-standing-5m", "discord.embed.five", Map.of());
    }

    private void announceOneMinute() {
        sentFiveMinute = true;
        sentOneMinute = true;
        sendTitle("title.one", settings.oneMinuteAudience(), Map.of());
        sendToAudience(settings.oneMinuteAudience(), "announcement.one", Map.of());
        sendDiscord("daily-last-standing-1m", "discord.embed.one", Map.of());
    }

    private void beginEvent() {
        removeBlacklistedQueuedPlayers();
        if (!settings.arenaConfigured()) {
            messages.sendConfigured(Bukkit.getConsoleSender(), "queue-arena-not-set");
            notifyQueued("queue-arena-not-set", Map.of());
            cancelScheduledRun("arena center not configured");
            return;
        }
        World world = Bukkit.getWorld(settings.worldName());
        if (world == null) {
            messages.sendConfigured(Bukkit.getConsoleSender(), "queue-world-error", FoMessageService.placeholders("world", settings.worldName()));
            notifyQueued("queue-world-error", Map.of("world", settings.worldName()));
            cancelScheduledRun("arena world unavailable");
            return;
        }
        if (!settings.returnConfigured()) {
            notifyQueued("queue-return-not-set", Map.of());
            cancelScheduledRun("return point not configured");
            return;
        }
        World returnWorld = Bukkit.getWorld(settings.returnWorldName());
        if (returnWorld == null) {
            notifyQueued("queue-return-world-error", Map.of("world", settings.returnWorldName()));
            cancelScheduledRun("return point world unavailable");
            return;
        }

        List<Player> entrants = queue.stream().map(Bukkit::getPlayer)
                .filter(player -> player != null && player.isOnline() && !settings.isBlacklisted(player.getName()))
                .limit(settings.maximumPlayers())
                .toList();
        List<LastStandingKits.Kit> eventKits = settings.inventoryMode() == InventoryMode.RANDOM_KIT
                ? kits.usable() : List.of();
        if (settings.inventoryMode() == InventoryMode.RANDOM_KIT && eventKits.isEmpty()) {
            notifyQueued("queue-no-kits", Map.of());
            messages.sendConfigured(Bukkit.getConsoleSender(), "queue-no-kits");
            cancelScheduledRun("no usable kits configured");
            return;
        }
        if (entrants.size() < settings.minimumPlayers()) {
            notifyQueued("queue-not-enough-player", Map.of());
            cancelScheduledRun("not enough players");
            return;
        }
        if (settings.radius() <= settings.finalBorderSize()) {
            notifyQueued("queue-arena-error", Map.of());
            cancelScheduledRun("invalid arena dimensions");
            return;
        }

        activeWorld = world;
        activeReturnPoint = new Location(returnWorld, settings.returnX(), settings.returnY(), settings.returnZ(),
                settings.returnYaw(), settings.returnPitch());
        activeArenaCenterX = settings.centerX();
        activeArenaCenterZ = settings.centerZ();
        activeArenaRadius = settings.radius();
        activeGracePeriod = settings.gracePeriod();
        activeCollapseAfter = settings.collapseAfter();
        activeFinalBorderSize = settings.finalBorderSize();
        activeShrinkSpeed = settings.shrinkSpeed();
        activeRollback = settings.rollback();
        activeInventoryMode = settings.inventoryMode();
        activeRollbackMaxBlocks = settings.rollbackMaxBlocks();
        initialItemEntities.clear();
        rollbackLimitNotified.clear();
        for (Entity entity : world.getEntities()) {
            if (entity instanceof Item item) {
                initialItemEntities.add(item.getUniqueId());
            }
        }
        borderSnapshot = BorderSnapshot.capture(world.getWorldBorder());
        oldPvp = world.getPVP();
        world.setPVP(true);
        WorldBorder border = world.getWorldBorder();
        border.setCenter(settings.centerX(), settings.centerZ());
        border.setSize(settings.radius() * 2.0);
        border.setDamageBuffer(settings.borderDamageBuffer());
        border.setDamageAmount(settings.borderDamageAmount());
        border.setWarningDistance(settings.borderWarningDistance());
        border.setWarningTime(settings.borderWarningTime());

        participants.clear();
        eliminationOrder.clear();
        returnStates.clear();
        blockSnapshots.clear();
        Location center = new Location(world, settings.centerX(), settings.centerY(), settings.centerZ());
        for (int index = 0; index < entrants.size(); index++) {
            Player player = entrants.get(index);
            if (!player.isOnline() || player.isDead() || !queue.contains(player.getUniqueId())
                    || settings.isBlacklisted(player.getName())) {
                continue;
            }
            UUID uuid = player.getUniqueId();
            participants.put(uuid, new Participant(uuid, player.getName()));
            PlayerReturnState returnState = PlayerReturnState.capture(player);
            returnStates.put(uuid, returnState);
            player.setGameMode(GameMode.SURVIVAL);
            player.setFlying(false);
            player.setAllowFlight(false);
            if (!isReadyEntrant(player, uuid)
                    || !teleportInternal(player, center)
                    || !isReadyEntrant(player, uuid)
                    || !isAtLocation(player.getLocation(), center)) {
                participants.remove(uuid);
                returnStates.remove(uuid);
                if (player.isDead()) {
                    pendingEntryRestores.remove(uuid);
                    pendingRespawnStates.put(uuid, returnState);
                } else if (player.isOnline()) {
                    returnPlayer(player, returnState, returnState.location());
                    messages.sendConfigured(player, "event-teleport-failed");
                } else {
                    pendingEntryRestores.put(uuid, returnState);
                }
                continue;
            }
            if (activeInventoryMode == InventoryMode.RANDOM_KIT) {
                try {
                    if (database.loadInventoryRestore(uuid) != null) {
                        throw new IllegalStateException("An earlier inventory restore is still pending");
                    }
                    String selected = selectedKits.get(uuid);
                    LastStandingKits.Kit kit = eventKits.stream()
                            .filter(candidate -> candidate.name().equalsIgnoreCase(selected))
                            .findFirst()
                            .orElseGet(() -> eventKits.get(ThreadLocalRandom.current().nextInt(eventKits.size())));
                    database.saveInventoryRestore(uuid, InventorySnapshot.capture(player).encode());
                    kit.equip(player);
                    participants.get(uuid).kitName = kit.name();
                } catch (Exception exception) {
                    plugin.getLogger().warning("Could not equip event kit for " + player.getName() + ": " + exception.getMessage());
                    participants.remove(uuid);
                    returnStates.remove(uuid);
                    returnPlayer(player, returnState, returnState.location());
                    messages.sendConfigured(player, "event-kit-entry-failed");
                    continue;
                }
            }
        }
        if (participants.size() < settings.minimumPlayers()) {
            for (Participant participant : participants.values()) {
                Player player = Bukkit.getPlayer(participant.uuid);
                if (player != null) {
                    returnPlayer(player, returnStates.get(participant.uuid), activeReturnPoint);
                }
            }
            cleanupArenaImmediately();
            cancelScheduledRun("participant teleport failed");
            resetState();
            return;
        }
        clearQueue();
        long createdEventId = 0L;
        try {
            createdEventId = database.createRun(scheduledDate == null ? LocalDate.now(settings.timezone()) : scheduledDate,
                    world.getName(), participants.size());
            databaseEventId = createdEventId;
            for (Participant participant : participants.values()) {
                database.recordParticipant(databaseEventId, participant.uuid, participant.name);
            }
        } catch (Exception exception) {
            if (createdEventId > 0L) {
                try {
                    database.finishRun(createdEventId, "CANCELLED", null, "");
                } catch (Exception cleanupException) {
                    plugin.getLogger().warning("Could not close partially persisted event: " + cleanupException.getMessage());
                }
            }
            databaseEventId = 0;
            plugin.getLogger().warning("Could not persist event start: " + exception.getMessage());
        }
        beginGracePeriod();
        for (Participant participant : participants.values()) {
            Player player = Bukkit.getPlayer(participant.uuid);
            if (player != null && player.isOnline() && !participant.eliminated) {
                player.setGlowing(true);
                if (activeInventoryMode == InventoryMode.RANDOM_KIT) {
                    messages.sendConfigured(player, "event-started-kit", FoMessageService.placeholders("kit", participant.kitName));
                } else {
                    messages.sendConfigured(player, "event-started");
                }
            }
        }
    }

    private boolean isReadyEntrant(Player player, UUID uuid) {
        return player.isOnline() && !player.isDead() && queue.contains(uuid)
                && !settings.isBlacklisted(player.getName())
                && player.getGameMode() == GameMode.SURVIVAL
                && !player.getAllowFlight() && !player.isFlying();
    }

    private void beginGracePeriod() {
        phase = EventPhase.GRACE_PERIOD;
        sentGraceCountdowns.clear();
        graceEndsAt = Instant.now().plus(activeGracePeriod == null ? Duration.ofSeconds(30) : activeGracePeriod);
        Map<String, String> placeholders = FoMessageService.placeholders(
                "remaining", displaySeconds(remainingGraceSeconds()));
        sendTitle("title.grace", TitleAudience.EVENT_WORLD, placeholders);
        sendToAudience(TitleAudience.EVENT_WORLD, "event-grace-start", placeholders);
    }

    private void tickGracePeriod(ZonedDateTime now) {
        long seconds = remainingGraceSeconds();
        for (int marker : GRACE_COUNTDOWN_MARKERS) {
            if (seconds <= marker && sentGraceCountdowns.add(marker)) {
                Map<String, String> placeholders = FoMessageService.placeholders("remaining", displaySeconds(seconds));
                sendTitle("title.grace", TitleAudience.EVENT_WORLD, placeholders);
                sendToAudience(TitleAudience.EVENT_WORLD, "event-grace-countdown", placeholders);
            }
        }
        if (graceEndsAt != null && !Instant.now().isBefore(graceEndsAt)) {
            phase = EventPhase.OPEN_BATTLE;
            graceEndsAt = null;
            eventStart = now;
            sendTitle("title.start", settings.startAudience(), Map.of());
            sendToAudience(settings.startAudience(), "announcement.start", Map.of());
            sendToAudience(TitleAudience.EVENT_WORLD, "event-grace-ended", Map.of());
            sendDiscord("daily-last-standing-start", "discord.embed.start", Map.of("players", String.valueOf(participants.size())));
        }
    }

    private void beginCollapse() {
        if (activeWorld == null) {
            return;
        }
        phase = EventPhase.COLLAPSE;
        collapseStarted = Instant.now();
        long seconds = Math.max(1L, (long) Math.ceil((activeArenaRadius * 2.0 - activeFinalBorderSize) / activeShrinkSpeed));
        activeWorld.getWorldBorder().setSize(activeFinalBorderSize, TimeUnit.SECONDS, seconds);
    }

    private void eliminate(Player player, String reason) {
        UUID uuid = player.getUniqueId();
        Participant participant = participants.get(uuid);
        if (participant == null || participant.eliminated) {
            return;
        }
        participant.eliminated = true;
        participant.reason = reason;
        player.setGlowing(false);
        eliminationOrder.add(uuid);
        if (databaseEventId > 0) {
            try {
                database.recordElimination(databaseEventId, uuid, participant.name, 0, reason);
            } catch (Exception exception) {
                plugin.getLogger().warning("Could not persist elimination: " + exception.getMessage());
            }
        }
        if (!reason.equals("disconnect") && player.isOnline() && !shuttingDown) {
            messages.sendConfigured(player, "event-eliminated");
        }
        checkWinner();
    }

    private void checkWinner() {
        if (!isActive() || ending) {
            return;
        }
        List<Participant> alive = participants.values().stream().filter(participant -> !participant.eliminated).toList();
        if (alive.size() <= 1) {
            finish(alive.isEmpty() ? null : alive.getFirst());
        }
    }

    private void finish(Participant winner) {
        if (!isActive() || ending) {
            return;
        }
        ending = true;
        List<Participant> ranked = new ArrayList<>();
        if (winner != null) {
            winner.placement = 1;
            ranked.add(winner);
        }
        List<UUID> reverse = new ArrayList<>(eliminationOrder);
        java.util.Collections.reverse(reverse);
        int nextPlacement = winner == null ? 1 : 2;
        for (UUID uuid : reverse) {
            Participant participant = participants.get(uuid);
            if (participant == null || ranked.contains(participant)) {
                continue;
            }
            participant.placement = nextPlacement++;
            ranked.add(participant);
        }
        for (Participant participant : participants.values()) {
            if (!ranked.contains(participant)) {
                participant.placement = nextPlacement++;
                ranked.add(participant);
            }
        }

        persistPlacements(ranked, winner);
        sendPodium(ranked, winner);
        if (activeInventoryMode == InventoryMode.RANDOM_KIT) {
            returnLivingParticipants();
        }
        if (winner != null) {
            sendTitle("title.winner", TitleAudience.ALL, Map.of("winner", winner.name));
            executeRewards(winner, 1, settings.firstRewards());
            rewardPlacement(ranked, 2, settings.secondRewards());
            rewardPlacement(ranked, 3, settings.thirdRewards());
        } else if (!shuttingDown) {
            sendToAudience(TitleAudience.ALL, "event-no-winner", Map.of());
        }
        if (winner != null) {
            sendDiscord("daily-last-standing-finished", "discord.embed.finished", Map.of(
                    "first", nameAt(ranked, 0),
                    "second", nameAt(ranked, 1),
                    "third", nameAt(ranked, 2)));
        } else {
            sendDiscord("daily-last-standing-no-winner", "discord.embed.no-winner", Map.of());
        }
        if (activeInventoryMode == InventoryMode.OWN_INVENTORY) {
            returnLivingParticipants();
        }
        beginBatchedCleanup(this::resetState);
    }

    private void returnLivingParticipants() {
        for (Participant participant : participants.values()) {
            if (!participant.eliminated) {
                Player player = Bukkit.getPlayer(participant.uuid);
                if (player != null) {
                    returnPlayer(player, returnStates.get(participant.uuid), activeReturnPoint);
                }
            }
        }
    }

    private void persistPlacements(List<Participant> ranked, Participant winner) {
        if (databaseEventId <= 0) {
            return;
        }
        try {
            for (Participant participant : ranked) {
                database.recordPlacement(databaseEventId, participant.uuid, participant.name, participant.placement);
            }
            database.finishRun(databaseEventId, winner == null ? "NO_WINNER" : "FINISHED",
                    winner == null ? null : winner.uuid, winner == null ? "" : winner.name);
        } catch (Exception exception) {
            plugin.getLogger().warning("Could not persist event result: " + exception.getMessage());
        }
    }

    private void executeRewards(Participant winner, int placement, List<String> commands) {
        for (String command : commands) {
            String rendered = command.replace("%player%", winner.name).replace("%uuid%", winner.uuid.toString());
            if (activeInventoryMode == InventoryMode.RANDOM_KIT && hasPendingInventoryRestore(winner.uuid)) {
                try {
                    database.queueKitReward(winner.uuid, winner.name, databaseEventId, placement, rendered);
                } catch (Exception exception) {
                    plugin.getLogger().warning("Could not queue kit reward for " + winner.name + ": " + exception.getMessage());
                }
                continue;
            }
            dispatchReward(winner.uuid, winner.name, databaseEventId, placement, rendered);
        }
    }

    private void dispatchReward(UUID uuid, String name, long eventId, int placement, String rendered) {
            boolean success = false;
            String error = "";
            try {
                success = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), rendered.startsWith("/") ? rendered.substring(1) : rendered);
                if (!success) {
                    error = "Command returned false";
                }
            } catch (Exception exception) {
                error = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
            }
            if (eventId > 0) {
                try {
                    database.recordReward(eventId, placement, uuid, rendered, success, error);
                } catch (Exception exception) {
                    plugin.getLogger().warning("Could not persist reward result: " + exception.getMessage());
                }
            }
            if (!success) {
                messages.sendConfigured(Bukkit.getConsoleSender(), "event-reward-failed", FoMessageService.placeholders(
                        "player", name, "error", error));
            }
    }

    private void rewardPlacement(List<Participant> ranked, int placement, List<String> commands) {
        if (ranked.size() >= placement) {
            executeRewards(ranked.get(placement - 1), placement, commands);
        }
    }

    private void sendPodium(List<Participant> ranked, Participant winner) {
        if (winner == null) {
            return;
        }
        sendToAudience(TitleAudience.ALL, "podium.header", Map.of());
        sendToAudience(TitleAudience.ALL, "podium.first", Map.of("player", nameAt(ranked, 0)));
        if (ranked.size() > 1) {
            sendToAudience(TitleAudience.ALL, "podium.second", Map.of("player", nameAt(ranked, 1)));
        }
        if (ranked.size() > 2) {
            sendToAudience(TitleAudience.ALL, "podium.third", Map.of("player", nameAt(ranked, 2)));
        }
    }

    private String nameAt(List<Participant> ranked, int index) {
        return index < ranked.size() ? ranked.get(index).name : "-";
    }

    private void sendTitle(String path, TitleAudience audience, Map<String, String> placeholders) {
        for (Player player : audiencePlayers(audience)) {
            PlayerTitleRenderer.send(messages, player, path, placeholders);
        }
    }

    private void sendToAudience(TitleAudience audience, String path, Map<String, String> placeholders) {
        for (Player player : audiencePlayers(audience)) {
            messages.sendConfigured(player, path, placeholders);
        }
    }

    private Collection<? extends Player> audiencePlayers(TitleAudience audience) {
        if (audience == TitleAudience.ALL) {
            return Bukkit.getOnlinePlayers();
        }
        if (audience == TitleAudience.PARTICIPANTS) {
            return participants.keySet().stream().map(Bukkit::getPlayer).filter(player -> player != null && player.isOnline()).toList();
        }
        World world = activeWorld != null ? activeWorld : Bukkit.getWorld(settings.worldName());
        if (world == null) {
            return List.of();
        }
        return world.getPlayers();
    }

    private void sendDiscord(String eventId, String embedPath, Map<String, String> placeholders) {
        if (discord == null) {
            return;
        }
        Map<String, String> values = new LinkedHashMap<>();
        values.put("prize", messages.render("discord.prize", "1000 coins", Map.of()));
        values.put("join_instruction", messages.render("discord.join-instruction", "/laststanding join", Map.of()));
        values.putAll(placeholders);
        DiscordWebhookEmbed.Builder embed = DiscordWebhookEmbed.builder()
                .title(FoText.plain(messages.render(embedPath + ".title", "", values)))
                .description(FoText.plain(messages.render(embedPath + ".description", "", values)))
                .color(parseDiscordEmbedColor(messages.render("discord.embed.color", "0x03fc88", Map.of())))
                .footer(FoText.plain(messages.render("discord.embed.footer", "Daily Last One Standing", values)))
                .timestampNow();
        discord.send(eventId, DiscordWebhookMessage.embed(embed.build()));
    }

    private int parseDiscordEmbedColor(String value) {
        String raw = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (raw.startsWith("0x")) {
            raw = raw.substring(2);
        }
        try {
            return Math.max(0, Math.min(0xFFFFFF, Integer.parseInt(raw, 16)));
        } catch (NumberFormatException ignored) {
            return 0x03FC88;
        }
    }

    private void notifyQueued(String path, Map<String, String> placeholders) {
        for (UUID uuid : queue) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                messages.sendConfigured(player, path, placeholders);
            }
        }
    }

    private void cancelScheduledRun(String reason) {
        registrationBossBar.hideAll();
        try {
            database.recordCancelled(scheduledDate == null ? LocalDate.now(settings.timezone()) : scheduledDate,
                    settings.worldName(), queue.size(), reason);
        } catch (Exception exception) {
            plugin.getLogger().warning("Could not persist cancelled event: " + exception.getMessage());
        }
        clearQueue();
        if (scheduledRun) {
            handledDate = scheduledDate;
        }
        scheduledRun = false;
        phase = EventPhase.IDLE;
        eventStart = null;
    }

    private boolean teleportInternal(Player player, Location location) {
        internalTeleports.add(player.getUniqueId());
        try {
            return player.teleport(location);
        } finally {
            internalTeleports.remove(player.getUniqueId());
        }
    }

    private boolean isAtLocation(Location actual, Location expected) {
        return actual.getWorld() != null && expected.getWorld() != null
                && actual.getWorld().getUID().equals(expected.getWorld().getUID())
                && Math.abs(actual.getX() - expected.getX()) < 0.001
                && Math.abs(actual.getY() - expected.getY()) < 0.001
                && Math.abs(actual.getZ() - expected.getZ()) < 0.001;
    }

    private void returnPlayer(Player player, PlayerReturnState state, Location destination) {
        if (state == null || destination == null || !player.isOnline()) {
            return;
        }
        boolean reached = false;
        try {
            reached = teleportInternal(player, destination) && isAtLocation(player.getLocation(), destination);
            if (!reached && player.isOnline() && !player.isDead()) {
                reached = teleportInternal(player, destination) && isAtLocation(player.getLocation(), destination);
            }
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("Return teleport failed for " + player.getName() + ": " + exception.getMessage());
        }
        if (!reached) {
            plugin.getLogger().warning("Could not teleport " + player.getName() + " to the configured destination.");
        }
        if (player.isDead()) {
            pendingEntryRestores.remove(player.getUniqueId());
            pendingRespawnStates.putIfAbsent(player.getUniqueId(), state);
            player.setGlowing(false);
            return;
        }
        restorePlayerState(player, state);
        player.setGlowing(false);
    }

    private void restorePlayerState(Player player, PlayerReturnState state) {
        if (state == null || !player.isOnline()) {
            return;
        }
        player.setGameMode(state.gameMode());
        player.setAllowFlight(state.allowFlight());
        player.setFlying(state.flying());
        restoreOriginalInventory(player);
    }

    private boolean hasPendingInventoryRestore(UUID uuid) {
        try {
            return database.loadInventoryRestore(uuid) != null;
        } catch (Exception exception) {
            plugin.getLogger().warning("Could not check pending inventory for " + uuid + ": " + exception.getMessage());
            return true;
        }
    }

    private boolean hasPendingKitWork(UUID uuid) {
        if (hasPendingInventoryRestore(uuid)) {
            return true;
        }
        try {
            return database.hasPendingKitRewards(uuid);
        } catch (Exception exception) {
            plugin.getLogger().warning("Could not check pending kit rewards for " + uuid + ": " + exception.getMessage());
            return true;
        }
    }

    private void restoreOriginalInventory(Player player) {
        try {
            String saved = database.loadInventoryRestore(player.getUniqueId());
            if (saved != null) {
                InventorySnapshot.decode(saved).restore(player);
                database.deleteInventoryRestore(player.getUniqueId());
            }
            runPendingKitRewards(player);
        } catch (Exception exception) {
            plugin.getLogger().warning("Could not restore original inventory for " + player.getName() + ": " + exception.getMessage());
            messages.sendConfigured(player, "event-kit-restore-failed");
        }
    }

    private void runPendingKitRewards(Player player) throws Exception {
        for (LastStandingDatabase.PendingKitReward reward : database.pendingKitRewards(player.getUniqueId())) {
            dispatchReward(player.getUniqueId(), reward.playerName(), reward.eventId(), reward.placement(), reward.command());
            database.deletePendingKitReward(reward.id());
        }
    }

    private String displayPhase() {
        String path = "phase." + phase.name().toLowerCase(Locale.ROOT);
        return messages.render(path, phase.name(), Map.of());
    }

    private String displayNumber(double value) {
        if (Math.rint(value) == value) {
            return String.valueOf((long) value);
        }
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private String displayMinutes(long seconds) {
        long minutes = Math.max(1L, (long) Math.ceil(seconds / 60.0));
        return minutes + (minutes == 1L ? " minute" : " minutes");
    }

    private long remainingRegistrationSeconds(ZonedDateTime now) {
        if (eventStart == null) {
            return 0L;
        }
        long milliseconds = Duration.between(now, eventStart).toMillis();
        return milliseconds <= 0L ? 0L : (milliseconds + 999L) / 1000L;
    }

    private void updateRegistrationBossBar(long remainingSeconds) {
        if (settings.registrationBossBarEnabled()) {
            registrationBossBar.update(remainingSeconds);
        } else {
            registrationBossBar.hideAll();
        }
    }

    private long remainingGraceSeconds() {
        if (graceEndsAt == null) {
            return 0L;
        }
        return Math.max(0L, (long) Math.ceil(Duration.between(Instant.now(), graceEndsAt).toMillis() / 1000.0));
    }

    private String displaySeconds(long seconds) {
        long display = Math.max(0L, seconds);
        return display + (display == 1L ? " second" : " seconds");
    }

    private void dropAndClearInventory(Player player) {
        Location location = player.getLocation();
        List<org.bukkit.inventory.ItemStack> stacks = new ArrayList<>();
        java.util.Collections.addAll(stacks, player.getInventory().getStorageContents());
        java.util.Collections.addAll(stacks, player.getInventory().getArmorContents());
        stacks.add(player.getInventory().getItemInOffHand());
        stacks.add(player.getItemOnCursor());
        for (org.bukkit.inventory.ItemStack stack : stacks) {
            if (stack != null && stack.getType() != Material.AIR && stack.getAmount() > 0) {
                player.getWorld().dropItemNaturally(location, stack.clone());
            }
        }
        player.getInventory().clear();
        player.getInventory().setArmorContents(null);
        player.getInventory().setItemInOffHand(null);
        player.setItemOnCursor(null);
    }

    private void clearTemporaryInventory(Player player) {
        player.getInventory().clear();
        player.getInventory().setArmorContents(null);
        player.getInventory().setItemInOffHand(null);
        player.setItemOnCursor(null);
    }

    private void beginBatchedCleanup(Runnable completion) {
        if (activeWorld == null) {
            completion.run();
            return;
        }
        restoreArenaWorldSettings();
        if (!activeRollback || blockSnapshots.isEmpty()) {
            removeEventItems();
            completion.run();
            return;
        }
        phase = EventPhase.CLEANUP;
        pendingBlockRestores = new ArrayList<>(blockSnapshots.values());
        pendingBlockRestoreIndex = 0;
        cleanupTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            int end = Math.min(pendingBlockRestores.size(), pendingBlockRestoreIndex + ROLLBACK_BLOCKS_PER_TICK);
            while (pendingBlockRestoreIndex < end) {
                restoreBlock(pendingBlockRestores.get(pendingBlockRestoreIndex++));
            }
            if (pendingBlockRestoreIndex >= pendingBlockRestores.size()) {
                cleanupTask.cancel();
                cleanupTask = null;
                pendingBlockRestores = List.of();
                pendingBlockRestoreIndex = 0;
                removeEventItems();
                completion.run();
            }
        }, 1L, 1L);
    }

    private void cleanupArenaImmediately() {
        if (activeWorld == null) {
            return;
        }
        restoreArenaWorldSettings();
        if (activeRollback) {
            for (BlockState state : blockSnapshots.values()) {
                restoreBlock(state);
            }
        }
        removeEventItems();
    }

    private void finishPendingCleanupImmediately() {
        if (cleanupTask != null) {
            cleanupTask.cancel();
            cleanupTask = null;
        }
        while (pendingBlockRestoreIndex < pendingBlockRestores.size()) {
            restoreBlock(pendingBlockRestores.get(pendingBlockRestoreIndex++));
        }
        pendingBlockRestores = List.of();
        pendingBlockRestoreIndex = 0;
        removeEventItems();
        resetState();
    }

    private void restoreArenaWorldSettings() {
        WorldBorder border = activeWorld.getWorldBorder();
        if (borderSnapshot != null) {
            borderSnapshot.restore(border);
        }
        activeWorld.setPVP(oldPvp);
    }

    private void restoreBlock(BlockState state) {
        try {
            state.update(true, false);
        } catch (Exception exception) {
            plugin.getLogger().warning("Could not restore arena block: " + exception.getMessage());
        }
    }

    private void removeEventItems() {
        if (activeWorld == null) {
            return;
        }
        for (Entity entity : new ArrayList<>(activeWorld.getEntities())) {
            if (entity instanceof Item item && !initialItemEntities.contains(item.getUniqueId())
                    && isInsideArena(entity.getLocation())) {
                entity.remove();
            }
        }
    }

    private void resetState() {
        selectedKits.clear();
        for (Participant participant : participants.values()) {
            if (!participant.eliminated) {
                Player player = Bukkit.getPlayer(participant.uuid);
                if (player != null && player.isOnline()) {
                    player.setGlowing(false);
                }
            }
        }
        if (scheduledRun) {
            handledDate = scheduledDate;
        }
        phase = EventPhase.IDLE;
        ending = false;
        scheduledRun = false;
        eventStart = null;
        collapseStarted = null;
        activeWorld = null;
        activeReturnPoint = null;
        activeArenaCenterX = 0.0;
        activeArenaCenterZ = 0.0;
        activeArenaRadius = 0.0;
        activeGracePeriod = null;
        activeCollapseAfter = null;
        activeFinalBorderSize = 0.0;
        activeShrinkSpeed = 0.0;
        activeRollback = false;
        activeInventoryMode = InventoryMode.OWN_INVENTORY;
        activeRollbackMaxBlocks = 0;
        borderSnapshot = null;
        databaseEventId = 0;
        participants.clear();
        returnStates.clear();
        eliminationOrder.clear();
        blockSnapshots.clear();
        pendingBlockRestores = List.of();
        pendingBlockRestoreIndex = 0;
        rollbackLimitNotified.clear();
        graceEndsAt = null;
        sentGraceCountdowns.clear();
        initialItemEntities.clear();
    }

    private record BlockKey(UUID world, int x, int y, int z) {
    }

    private static final class Participant {
        private final UUID uuid;
        private final String name;
        private String kitName = "";
        private boolean eliminated;
        private int placement;
        private String reason = "";

        private Participant(UUID uuid, String name) {
            this.uuid = uuid;
            this.name = name;
        }
    }

    private record PlayerReturnState(Location location, GameMode gameMode, boolean allowFlight,
                                     boolean flying) {
        private static PlayerReturnState capture(Player player) {
            return new PlayerReturnState(player.getLocation().clone(), player.getGameMode(),
                    player.getAllowFlight(), player.isFlying());
        }
    }

    private record BorderSnapshot(double centerX, double centerZ, double size, double damageBuffer,
                                  double damageAmount, int warningDistance, int warningTime) {
        private static BorderSnapshot capture(WorldBorder border) {
            return new BorderSnapshot(border.getCenter().getX(), border.getCenter().getZ(), border.getSize(),
                    border.getDamageBuffer(), border.getDamageAmount(), border.getWarningDistance(), border.getWarningTime());
        }

        private void restore(WorldBorder border) {
            border.setCenter(centerX, centerZ);
            border.setSize(size);
            border.setDamageBuffer(damageBuffer);
            border.setDamageAmount(damageAmount);
            border.setWarningDistance(warningDistance);
            border.setWarningTime(warningTime);
        }
    }
}
