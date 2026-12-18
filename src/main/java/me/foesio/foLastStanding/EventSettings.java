package me.foesio.foLastStanding;

import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

public record EventSettings(
        boolean enabled,
        LocalTime startTime,
        ZoneId timezone,
        int registrationMinutes,
        boolean registrationBossBarEnabled,
        int minimumPlayers,
        int maximumPlayers,
        InventoryMode inventoryMode,
        List<String> blacklistedPlayers,
        String worldName,
        boolean arenaConfigured,
        String returnWorldName,
        boolean returnConfigured,
        double returnX,
        double returnY,
        double returnZ,
        float returnYaw,
        float returnPitch,
        double centerX,
        double centerY,
        double centerZ,
        double radius,
        boolean buildingEnabled,
        boolean rollback,
        int rollbackMaxBlocks,
        Duration gracePeriod,
        Duration collapseAfter,
        double finalBorderSize,
        double shrinkSpeed,
        double borderDamageBuffer,
        double borderDamageAmount,
        int borderWarningDistance,
        int borderWarningTime,
        Set<String> blockedCommands,
        boolean preventPortals,
        boolean preventExternalTeleport,
        TitleAudience registrationAudience,
        TitleAudience fiveMinuteAudience,
        TitleAudience oneMinuteAudience,
        TitleAudience startAudience,
        List<String> firstRewards,
        List<String> secondRewards,
        List<String> thirdRewards
) {

    public static EventSettings load(FileConfiguration config) {
        LocalTime start = parseTime(config.getString("schedule.time", "16:30"), LocalTime.of(16, 30));
        ZoneId zone = parseZone(config.getString("schedule.timezone", "America/Chicago"), ZoneId.of("America/Chicago"));
        int max = clamp(config.getInt("players.maximum", 100), 2, 1000);
        int min = clamp(config.getInt("players.minimum", 2), 2, max);
        double radius = Math.max(5.0, config.getDouble("arena.radius", 100.0));
        boolean bossBarEnabled = config.getBoolean("bossbar.enabled", true);

        return new EventSettings(
                config.getBoolean("schedule.enabled", true),
                start,
                zone,
                clamp(config.getInt("schedule.registration-minutes", 15), bossBarEnabled ? 5 : 1, 1440),
                bossBarEnabled,
                min,
                max,
                InventoryMode.parse(config.getString("players.inventory-mode", "own-inventory")),
                cleanCommands(config.getStringList("players.blacklist")),
                clean(config.getString("arena.world", ""), ""),
                isArenaConfigured(config),
                clean(config.getString("return-point.world", ""), ""),
                isReturnConfigured(config),
                config.getDouble("return-point.x", 0.5),
                config.getDouble("return-point.y", 80.0),
                config.getDouble("return-point.z", 0.5),
                (float) config.getDouble("return-point.yaw", 0.0),
                (float) config.getDouble("return-point.pitch", 0.0),
                config.getDouble("arena.center.x", 0.5),
                config.getDouble("arena.center.y", 80.0),
                config.getDouble("arena.center.z", 0.5),
                radius,
                config.getBoolean("arena.building-enabled", true),
                config.getBoolean("arena.rollback", true),
                clamp(config.getInt("arena.rollback-max-blocks", 50000), 1000, 500000),
                nonNegativeDuration(config.getString("arena.grace-period", "30s"), Duration.ofSeconds(30)),
                parseDuration(config.getString("arena.border.collapse-after", "5m"), Duration.ofMinutes(5)),
                Math.max(1.0, config.getDouble("arena.border.final-size", 5.0)),
                Math.max(0.01, config.getDouble("arena.border.shrink-speed", 8.0)),
                Math.max(0.0, config.getDouble("arena.border.damage-buffer", 0.0)),
                Math.max(0.0, config.getDouble("arena.border.damage-amount", 1.0)),
                Math.max(0, config.getInt("arena.border.warning-distance", 8)),
                Math.max(0, config.getInt("arena.border.warning-time", 10)),
                commandRoots(config.getStringList("rules.blocked-commands")),
                config.getBoolean("rules.prevent-portals", true),
                config.getBoolean("rules.prevent-external-teleport", true),
                audience(config, "announcements.registration-audience", TitleAudience.ALL),
                audience(config, "announcements.five-minute-audience", TitleAudience.ALL),
                audience(config, "announcements.one-minute-audience", TitleAudience.ALL),
                audience(config, "announcements.start-audience", TitleAudience.PARTICIPANTS),
                cleanCommands(config.getStringList("rewards.first")),
                cleanCommands(config.getStringList("rewards.second")),
                cleanCommands(config.getStringList("rewards.third"))
        );
    }

    public static void ensureDefaults(JavaPlugin plugin) {
        FileConfiguration config = plugin.getConfig();
        config.options().copyDefaults(true);
        if (!config.isSet("players.inventory-mode")) {
            config.set("players.inventory-mode", InventoryMode.OWN_INVENTORY.configValue());
        }
        if (!config.contains("config-version")) {
            config.set("config-version", 1);
        }
        ensureBossBarRegistrationDuration(config);
        plugin.saveConfig();
    }

    static void ensureBossBarRegistrationDuration(FileConfiguration config) {
        if (config.getBoolean("bossbar.enabled", true)
                && config.getInt("schedule.registration-minutes", 15) < 5) {
            config.set("schedule.registration-minutes", 5);
        }
    }

    private static TitleAudience audience(FileConfiguration config, String path, TitleAudience fallback) {
        return TitleAudience.parse(config.getString(path, fallback.name()), fallback);
    }

    private static boolean isArenaConfigured(FileConfiguration config) {
        return !clean(config.getString("arena.world", ""), "").isBlank()
                && config.isSet("arena.center.x")
                && config.isSet("arena.center.y")
                && config.isSet("arena.center.z");
    }

    private static boolean isReturnConfigured(FileConfiguration config) {
        return !clean(config.getString("return-point.world", ""), "").isBlank()
                && config.isSet("return-point.x")
                && config.isSet("return-point.y")
                && config.isSet("return-point.z");
    }

    private static Set<String> commandRoots(List<String> values) {
        Set<String> roots = new LinkedHashSet<>();
        for (String value : values) {
            String root = normalizeCommand(value);
            if (!root.isBlank()) {
                roots.add(root);
            }
        }
        return Set.copyOf(roots);
    }

    private static List<String> cleanCommands(List<String> commands) {
        return commands == null ? List.of() : commands.stream()
                .map(value -> value == null ? "" : value.trim())
                .filter(value -> !value.isBlank())
                .toList();
    }

    public static String normalizeCommand(String input) {
        String value = clean(input, "").toLowerCase(Locale.ROOT);
        while (value.startsWith("/")) {
            value = value.substring(1);
        }
        int space = value.indexOf(' ');
        if (space >= 0) {
            value = value.substring(0, space);
        }
        int colon = value.indexOf(':');
        if (colon >= 0) {
            value = value.substring(colon + 1);
        }
        return value.trim();
    }

    public boolean isBlacklisted(String playerName) {
        return playerName != null && blacklistedPlayers.stream()
                .anyMatch(name -> name.equalsIgnoreCase(playerName));
    }

    private static LocalTime parseTime(String value, LocalTime fallback) {
        try {
            return LocalTime.parse(clean(value, ""));
        } catch (DateTimeParseException exception) {
            return fallback;
        }
    }

    private static Duration nonNegativeDuration(String value, Duration fallback) {
        Duration parsed = parseDuration(value, fallback);
        return parsed.isNegative() ? fallback : parsed;
    }

    private static ZoneId parseZone(String value, ZoneId fallback) {
        try {
            return ZoneId.of(clean(value, ""));
        } catch (Exception exception) {
            return fallback;
        }
    }

    public static Duration parseDuration(String value, Duration fallback) {
        String input = clean(value, "").toLowerCase(Locale.ROOT);
        if (input.isBlank()) {
            return fallback;
        }
        try {
            if (input.matches("\\d+")) {
                return Duration.ofSeconds(Long.parseLong(input));
            }
            long amount = Long.parseLong(input.substring(0, input.length() - 1));
            return switch (input.charAt(input.length() - 1)) {
                case 's' -> Duration.ofSeconds(amount);
                case 'm' -> Duration.ofMinutes(amount);
                case 'h' -> Duration.ofHours(amount);
                case 'd' -> Duration.ofDays(amount);
                default -> fallback;
            };
        } catch (NumberFormatException exception) {
            return fallback;
        }
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static String clean(String value, String fallback) {
        String cleaned = value == null ? "" : value.trim();
        return cleaned.isBlank() ? fallback : cleaned;
    }
}
