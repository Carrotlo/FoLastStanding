package me.foesio.foLastStanding;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import me.foesio.core.command.FoAdminCommand;
import me.foesio.core.message.FoMessageService;
import me.foesio.core.sound.FoAdminSounds;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

/** Routes blacklist moderation through the admin command without granting other admin actions. */
public final class LastStandingBlacklistCommand implements TabExecutor {

    private static final String ADMIN_PERMISSION = "folaststanding.admin";
    private static final String BLACKLIST_PERMISSION = "folaststanding.blacklist";

    private final FoAdminCommand adminCommand;
    private final FoMessageService messages;
    private final LastStandingEventManager manager;
    private final FoAdminSounds sounds;

    public LastStandingBlacklistCommand(FoAdminCommand adminCommand, FoMessageService messages,
                                        LastStandingEventManager manager, FoAdminSounds sounds) {
        this.adminCommand = adminCommand;
        this.messages = messages;
        this.manager = manager;
        this.sounds = sounds;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String action = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        if (action.equals("blacklist") || action.equals("unblacklist")) {
            if (!canManageBlacklist(sender)) {
                messages.sendConfigured(sender, "no-permission");
                sounds.updateError(sender);
                return true;
            }
            if (args.length != 2 || args[1].isBlank()) {
                messages.sendConfigured(sender, "admin-usage", FoMessageService.placeholders(
                        "label", label, "usage", action + " <player>"));
                sounds.updateError(sender);
                return true;
            }
            String name = args[1].trim();
            if (action.equals("blacklist")) {
                if (manager.addBlacklistedPlayer(name)) {
                    messages.sendConfigured(sender, "blacklist-added", FoMessageService.placeholders("player", name));
                } else {
                    messages.sendConfigured(sender, "blacklist-already-added", FoMessageService.placeholders("player", name));
                    sounds.updateError(sender);
                }
            } else if (manager.removeBlacklistedPlayer(name)) {
                messages.sendConfigured(sender, "blacklist-removed", FoMessageService.placeholders("player", name));
            } else {
                messages.sendConfigured(sender, "blacklist-not-found", FoMessageService.placeholders("player", name));
                sounds.updateError(sender);
            }
            return true;
        }

        if (!sender.hasPermission(ADMIN_PERMISSION) && sender.hasPermission(BLACKLIST_PERMISSION)) {
            if (args.length == 0) {
                messages.sendList(sender, "blacklist-help", Map.of("label", label));
            } else {
                messages.sendConfigured(sender, "no-permission");
                sounds.updateError(sender);
            }
            return true;
        }
        return adminCommand.onCommand(sender, command, label, args);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        boolean admin = sender.hasPermission(ADMIN_PERMISSION);
        boolean blacklist = canManageBlacklist(sender);
        if (args.length <= 1) {
            Set<String> options = new LinkedHashSet<>();
            if (admin) {
                options.addAll(adminCommand.onTabComplete(sender, command, alias, args));
            }
            if (blacklist) {
                options.add("blacklist");
                options.add("unblacklist");
            }
            return filter(options, args.length == 0 ? "" : args[0]);
        }
        if (blacklist && args.length == 2 && args[0].equalsIgnoreCase("blacklist")) {
            List<String> names = new ArrayList<>();
            for (Player online : Bukkit.getOnlinePlayers()) {
                if (!manager.settings().isBlacklisted(online.getName())
                        && (!(sender instanceof Player viewer) || viewer.canSee(online))) {
                    names.add(online.getName());
                }
            }
            return filter(names, args[1]);
        }
        if (blacklist && args.length == 2 && args[0].equalsIgnoreCase("unblacklist")) {
            return filter(manager.settings().blacklistedPlayers(), args[1]);
        }
        return admin ? adminCommand.onTabComplete(sender, command, alias, args) : List.of();
    }

    private boolean canManageBlacklist(CommandSender sender) {
        return sender.hasPermission(ADMIN_PERMISSION) || sender.hasPermission(BLACKLIST_PERMISSION);
    }

    private static List<String> filter(Iterable<String> values, String input) {
        String prefix = input == null ? "" : input.toLowerCase(Locale.ROOT);
        List<String> matches = new ArrayList<>();
        for (String value : values) {
            if (value.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                matches.add(value);
            }
        }
        return matches;
    }
}
