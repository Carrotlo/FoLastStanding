package me.foesio.foLastStanding;

import java.util.List;
import java.util.Locale;
import me.foesio.core.message.FoMessageService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

public final class LastStandingCommand implements CommandExecutor, TabCompleter {

    private final FoMessageService messages;
    private final LastStandingEventManager manager;
    private final KitSelectionMenu kitMenu;

    public LastStandingCommand(FoMessageService messages, LastStandingEventManager manager, KitSelectionMenu kitMenu) {
        this.messages = messages;
        this.manager = manager;
        this.kitMenu = kitMenu;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String subcommand = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
        switch (subcommand) {
            case "join" -> {
                if (!(sender instanceof Player player)) {
                    messages.sendConfigured(sender, "player-only");
                    return true;
                }
                if (manager.settings().inventoryMode() == InventoryMode.RANDOM_KIT && !kitMenu.ready()) {
                    messages.sendConfigured(player, "queue-kit-menu-unavailable");
                    return true;
                }
                if (manager.join(player)) {
                    kitMenu.openSelection(player);
                }
            }
            case "leave" -> {
                if (!(sender instanceof Player player)) {
                    messages.sendConfigured(sender, "player-only");
                    return true;
                }
                manager.leave(player);
            }
            case "status" -> manager.sendStatus(sender);
            case "help" -> messages.sendList(sender, "queue-help");
            default -> messages.sendList(sender, "queue-help");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return List.of("join", "leave", "status", "help").stream()
                    .filter(value -> value.startsWith(args[0].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        return List.of();
    }
}
