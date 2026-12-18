package me.foesio.foLastStanding;

import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import me.foesio.core.FoCoreContext;
import me.foesio.core.dialog.ConfirmationDialogRequest;
import me.foesio.core.dialog.DialogIcons;
import me.foesio.core.dialog.TextDialogRequest;
import me.foesio.core.editor.CursorItemEditor;
import me.foesio.core.editor.EditorDialogInputs;
import me.foesio.core.editor.EditorItemFactory;
import me.foesio.core.gui.EntryBrowserClick;
import me.foesio.core.gui.EntryBrowserHolder;
import me.foesio.core.gui.EntryBrowserMenus;
import me.foesio.core.gui.EntryBrowserRequest;
import me.foesio.core.gui.GuiTitles;
import me.foesio.core.message.FoMessageService;
import me.foesio.core.sound.FoEditorSounds;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class LastStandingEditor implements Listener {

    private final JavaPlugin plugin;
    private final FoCoreContext core;
    private final FoMessageService messages;
    private final LastStandingEventManager manager;
    private final LastStandingKits kits;
    private final FoEditorSounds sounds;
    private final Map<UUID, EntryKind> rewardPromptKinds = new HashMap<>();
    private final Map<UUID, EntryKind> searchKinds = new HashMap<>();

    public LastStandingEditor(JavaPlugin plugin, FoCoreContext core, FoMessageService messages,
                              LastStandingEventManager manager, LastStandingKits kits, FoEditorSounds sounds) {
        this.plugin = plugin;
        this.core = core;
        this.messages = messages;
        this.manager = manager;
        this.kits = kits;
        this.sounds = sounds;
    }

    public void open(Player player) {
        sounds.open(player);
        openMain(player);
        messages.sendConfigured(player, "editor-opened");
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Object holder = event.getView().getTopInventory().getHolder();
        if (!(holder instanceof EditorHolder) && !(holder instanceof EntryBrowserHolder)
                && !(holder instanceof KitEditorHolder)) {
            return;
        }
        if (!player.hasPermission("folaststanding.admin")) {
            event.setCancelled(true);
            messages.sendConfigured(player, "no-permission");
            player.closeInventory();
            return;
        }
        if (holder instanceof KitEditorHolder kitEditor) {
            boolean top = event.getClickedInventory() != null
                    && event.getClickedInventory().equals(event.getView().getTopInventory());
            if (!top && (event.getClick() == ClickType.LEFT || event.getClick() == ClickType.RIGHT)) {
                return;
            }
            event.setCancelled(true);
            if (top) {
                handleKitEditor(player, kitEditor, event.getSlot(), event.getClick(), event.getView().getTopInventory());
            }
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() == null || !event.getClickedInventory().equals(event.getView().getTopInventory())) {
            return;
        }
        if (holder instanceof EntryBrowserHolder browser) {
            if (browser.request().context() instanceof KitBrowserContext) {
                handleKitBrowser(player, browser, event.getSlot(), event.getClick());
            } else {
                handleBrowser(player, browser, event.getSlot(), event.getClick());
            }
        } else {
            handleEditor(player, (EditorHolder) holder, event.getSlot());
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        Object holder = event.getView().getTopInventory().getHolder();
        if (holder instanceof KitEditorHolder) {
            if (event.getRawSlots().stream().anyMatch(slot -> slot < event.getView().getTopInventory().getSize())) {
                event.setCancelled(true);
            }
            return;
        }
        if (holder instanceof EditorHolder || holder instanceof EntryBrowserHolder) {
            event.setCancelled(true);
        }
    }

    private void openMain(Player player) {
        Inventory inventory = Bukkit.createInventory(new EditorHolder(EditorPage.MAIN), 45,
                GuiTitles.smallCaps("FoLastStanding Editor"));
        fill(inventory);
        EventSettings settings = manager.settings();
        inventory.setItem(10, button(player, Material.CLOCK, "Schedule", List.of(
                "Time: " + settings.startTime()), "edit schedule"));
        inventory.setItem(11, button(player, Material.MAP, "Timezone", List.of(
                settings.timezone().getId()), "edit timezone"));
        inventory.setItem(12, button(player, Material.PLAYER_HEAD, "Minimum Players", List.of(
                String.valueOf(settings.minimumPlayers())), "edit minimum players"));
        inventory.setItem(13, button(player, Material.PLAYER_HEAD, "Maximum Players", List.of(
                String.valueOf(settings.maximumPlayers())), "edit maximum players"));
        inventory.setItem(14, button(player, Material.COMPASS, "Arena", List.of(
                "World: " + (settings.arenaConfigured() ? settings.worldName() : "Not set"),
                "Click to save your current location as center."), "set arena center"));
        inventory.setItem(15, button(player, Material.TARGET, "Arena Radius", List.of(
                "Current radius: " + settings.radius()), "edit arena radius"));
        inventory.setItem(16, button(player, Material.IRON_BARS, "Border", List.of(
                "Shrink speed: " + settings.shrinkSpeed() + " blocks/sec"), "edit border speed"));
        inventory.setItem(19, button(player, Material.SAND, "Registration", List.of(
                settings.registrationMinutes() + " minutes before start"), "edit registration"));
        inventory.setItem(20, button(player, Material.LEVER, "Daily Event", List.of(
                "State: " + state(settings.enabled())), "toggle daily event"));
        inventory.setItem(21, button(player, Material.BRICKS, "Building", List.of(
                "State: " + state(settings.buildingEnabled())), "toggle building"));
        inventory.setItem(22, button(player, Material.RECOVERY_COMPASS, "Rollback", List.of(
                "State: " + state(settings.rollback()),
                "Restores blocks changed during the event.",
                "Turn this off only if arena changes should remain."), "toggle rollback"));
        inventory.setItem(23, button(player, Material.BARRIER, "Blocked Commands", List.of(
                "Entries: " + settings.blockedCommands().size(),
                "Manage commands blocked during the event."), "manage blocked commands"));
        inventory.setItem(24, button(player, Material.GOLD_INGOT, "Rewards", List.of(
                "First: " + settings.firstRewards().size() + " commands",
                "Second: " + settings.secondRewards().size() + " commands",
                "Third: " + settings.thirdRewards().size() + " commands",
                "Manage console reward commands."), "manage rewards"));
        inventory.setItem(25, button(player, Material.OBSIDIAN, "Portals", List.of(
                "Blocked during the event: " + state(settings.preventPortals()),
                "Prevents participants using Nether and End portals."), "toggle portal blocking"));
        inventory.setItem(28, button(player, Material.CLOCK, "Countdown Boss Bar", List.of(
                "State: " + state(settings.registrationBossBarEnabled()),
                "Shown to everyone during the final five minutes."), "toggle countdown boss bar"));
        inventory.setItem(29, button(player, Material.PLAYER_HEAD, "Player Blacklist", List.of(
                "Entries: " + settings.blacklistedPlayers().size(),
                "Listed players cannot enter the event.",
                "Names match regardless of capitalization."), "manage player blacklist"));
        inventory.setItem(30, button(player, Material.CHEST, "Inventory Mode", List.of(
                "Current: " + (settings.inventoryMode() == InventoryMode.RANDOM_KIT ? "Random Kit" : "Own Inventory"),
                "Random Kit restores players' own items afterward."), "cycle inventory mode"));
        inventory.setItem(31, button(player, Material.IRON_SWORD, "Event Kits", List.of(
                "Kits: " + kits.names().size(),
                "Manage random kits and their items."), "manage event kits"));
        player.openInventory(inventory);
    }

    private void openRewards(Player player) {
        Inventory inventory = Bukkit.createInventory(new EditorHolder(EditorPage.REWARDS), 27,
                GuiTitles.smallCaps("Rewards"));
        fill(inventory);
        inventory.setItem(10, button(player, Material.GOLD_BLOCK, "First Place", List.of(
                "Console commands: " + manager.settings().firstRewards().size(),
                "Runs when the winner is decided.",
                "Supports %player% and %uuid%."), "edit first rewards"));
        inventory.setItem(11, button(player, Material.IRON_BLOCK, "Second Place", List.of(
                "Console commands: " + manager.settings().secondRewards().size(),
                "Runs for the second-place player.",
                "Supports %player% and %uuid%."), "edit second rewards"));
        inventory.setItem(12, button(player, Material.COPPER_BLOCK, "Third Place", List.of(
                "Console commands: " + manager.settings().thirdRewards().size(),
                "Runs for the third-place player.",
                "Supports %player% and %uuid%."), "edit third rewards"));
        inventory.setItem(22, EditorItemFactory.back());
        player.openInventory(inventory);
    }

    private void handleEditor(Player player, EditorHolder holder, int slot) {
        if (holder.page == EditorPage.REWARDS) {
            switch (slot) {
                case 10 -> openEntries(player, EntryKind.FIRST, 0, "");
                case 11 -> openEntries(player, EntryKind.SECOND, 0, "");
                case 12 -> openEntries(player, EntryKind.THIRD, 0, "");
                case 22 -> openMain(player);
                default -> { }
            }
            return;
        }
        switch (slot) {
            case 10 -> prompt(player, Prompt.TIME, "Schedule time", String.valueOf(manager.settings().startTime()));
            case 11 -> prompt(player, Prompt.TIMEZONE, "Schedule timezone", manager.settings().timezone().getId());
            case 12 -> prompt(player, Prompt.MINIMUM, "Minimum players", String.valueOf(manager.settings().minimumPlayers()));
            case 13 -> prompt(player, Prompt.MAXIMUM, "Maximum players", String.valueOf(manager.settings().maximumPlayers()));
            case 14 -> saveCenter(player);
            case 15 -> prompt(player, Prompt.RADIUS, "Arena radius", String.valueOf(manager.settings().radius()));
            case 16 -> prompt(player, Prompt.SHRINK_SPEED, "Border shrink speed", String.valueOf(manager.settings().shrinkSpeed()));
            case 19 -> prompt(player, Prompt.REGISTRATION, "Registration minutes", String.valueOf(manager.settings().registrationMinutes()));
            case 20 -> toggleSchedule(player);
            case 21 -> toggleBuilding(player);
            case 22 -> toggleRollback(player);
            case 23 -> openEntries(player, EntryKind.BLOCKED, 0, "");
            case 24 -> openRewards(player);
            case 25 -> togglePortalBlocking(player);
            case 28 -> toggleCountdownBossBar(player);
            case 29 -> openEntries(player, EntryKind.BLACKLIST, 0, "");
            case 30 -> toggleInventoryMode(player);
            case 31 -> openKitBrowser(player, 0, "");
            default -> { }
        }
    }

    private void handleBrowser(Player player, EntryBrowserHolder holder, int slot, ClickType clickType) {
        EntryBrowserClick click = EntryBrowserMenus.handleClick(slot, holder, clickType);
        EntryBrowserRequest request = holder.request();
        if (!(request.context() instanceof BrowserContext context)) {
            openMain(player);
            return;
        }
        switch (click.action()) {
            case BACK -> openMain(player);
            case ADD -> {
                if (context.kind != EntryKind.BLOCKED && context.kind != EntryKind.BLACKLIST) {
                    rewardPromptKinds.put(player.getUniqueId(), context.kind);
                }
                Prompt prompt = switch (context.kind) {
                    case BLOCKED -> Prompt.BLOCKED;
                    case BLACKLIST -> Prompt.BLACKLIST;
                    default -> Prompt.REWARD;
                };
                String title = switch (context.kind) {
                    case BLOCKED -> "Blocked command";
                    case BLACKLIST -> "Player name";
                    default -> "Reward command";
                };
                prompt(player, prompt, title, "",
                        () -> openEntries(player, context.kind, request.page(), request.filter()));
            }
            case ENTRY -> {
                if (removeEntry(context.kind, click.entryId())) {
                    sounds.delete(player);
                    messages.sendConfigured(player, "editor-entry-removed", FoMessageService.placeholders("entry", click.entryId()));
                } else {
                    messages.sendConfigured(player, "editor-entry-missing");
                }
                openEntries(player, context.kind, request.page(), request.filter());
            }
            case SEARCH -> {
                searchKinds.put(player.getUniqueId(), context.kind);
                prompt(player, Prompt.SEARCH, "Search entries", request.filter(),
                        () -> openEntries(player, context.kind, request.page(), request.filter()));
            }
            case CLEAR_SEARCH -> openEntries(player, context.kind, 0, "");
            case PREVIOUS_PAGE -> openEntries(player, context.kind, request.page() - 1, request.filter());
            case NEXT_PAGE -> openEntries(player, context.kind, request.page() + 1, request.filter());
            default -> { }
        }
    }

    private void openEntries(Player player, EntryKind kind, int page, String filter) {
        List<String> values = values(kind).stream()
                .filter(value -> filter == null || filter.isBlank()
                        || value.toLowerCase(Locale.ROOT).contains(filter.toLowerCase(Locale.ROOT)))
                .toList();
        List<EntryBrowserRequest.Entry> entries = values.stream()
                .map(value -> EntryBrowserRequest.Entry.of(value, EditorItemFactory.button(player,
                        kind == EntryKind.BLOCKED ? Material.BARRIER
                                : kind == EntryKind.BLACKLIST ? Material.PLAYER_HEAD : Material.PAPER,
                        kind == EntryKind.BLOCKED ? "Blocked: " + value : value,
                        kind == EntryKind.BLOCKED || kind == EntryKind.BLACKLIST
                                ? List.of("Click to remove this entry.")
                                : List.of("Runs as the server console.", "Click to remove this command."),
                        "remove entry")))
                .toList();
        EntryBrowserRequest request = EntryBrowserRequest.builder()
                .title(GuiTitles.smallCaps(kind == EntryKind.BLOCKED ? "Blocked Commands"
                        : kind == EntryKind.BLACKLIST ? "Player Blacklist" : rewardPlacementName(kind) + " Console Commands"))
                .entries(entries)
                .page(page)
                .filter(filter == null ? "" : filter)
                .showBack(true)
                .context(new BrowserContext(kind))
                .addButton(EditorItemFactory.button(player, Material.ANVIL,
                        kind == EntryKind.BLOCKED ? "Add Entry"
                                : kind == EntryKind.BLACKLIST ? "Add Player" : "Add Console Command",
                        kind == EntryKind.BLOCKED ? List.of("Add a new entry.")
                                : kind == EntryKind.BLACKLIST ? List.of("Enter a player name.")
                                : List.of("Runs as the server console.", "Use %player% or %uuid%."),
                        "add entry"))
                .emptyItem(EditorItemFactory.item(player, Material.PAPER, "No entries",
                        kind == EntryKind.BLOCKED || kind == EntryKind.BLACKLIST
                                ? List.of("Use the add button to add one.")
                                : List.of("Use Add Console Command to create one.", "Supports %player% and %uuid%.")))
                .build();
        EntryBrowserMenus.open(player, request);
    }

    private void openKitBrowser(Player player, int page, String filter) {
        String search = filter == null ? "" : filter;
        List<String> configuredNames = kits.names();
        List<EntryBrowserRequest.Entry> entries = configuredNames.stream()
                .filter(name -> search.isBlank() || name.toLowerCase(Locale.ROOT).contains(search.toLowerCase(Locale.ROOT)))
                .map(name -> {
                    List<String> information;
                    try {
                        LastStandingKits.Kit kit = kits.get(name);
                        information = configuredNames.indexOf(name) >= LastStandingKits.MAX_KITS
                                ? List.of("Inactive: only the first three kits are used.", "Click to edit or remove this kit.")
                                : List.of("Items: " + kit.itemCount(), "Click to edit this kit.");
                    } catch (IllegalStateException exception) {
                        information = List.of("Item data could not be read.", "Check kits.yml before using this kit.");
                    }
                    return EntryBrowserRequest.Entry.of(name, button(player, Material.CHEST,
                            name, information, "edit kit items"));
                })
                .toList();
        EntryBrowserRequest request = EntryBrowserRequest.builder()
                .title(GuiTitles.smallCaps("Event Kits"))
                .entries(entries)
                .page(page)
                .filter(search)
                .showBack(true)
                .context(new KitBrowserContext())
                .addButton(button(player, Material.ANVIL, "Add Kit",
                        List.of(kits.names().size() >= LastStandingKits.MAX_KITS
                                ? "Maximum of three kits reached."
                                : "Create a named kit, then edit its items."), "add kit"))
                .emptyItem(EditorItemFactory.item(player, Material.CHEST, "No kits",
                        List.of("Use Add Kit to create one.")))
                .build();
        EntryBrowserMenus.open(player, request);
    }

    private void handleKitBrowser(Player player, EntryBrowserHolder holder, int slot, ClickType clickType) {
        EntryBrowserClick click = EntryBrowserMenus.handleClick(slot, holder, clickType);
        EntryBrowserRequest request = holder.request();
        switch (click.action()) {
            case BACK -> { sounds.back(player); openMain(player); }
            case ADD -> prompt(player, Prompt.KIT_NAME, "Kit name", "",
                    () -> openKitBrowser(player, request.page(), request.filter()));
            case ENTRY -> openKitEditor(player, click.entryId(), request.page(), request.filter());
            case SEARCH -> prompt(player, Prompt.KIT_SEARCH, "Search kits", "",
                    () -> openKitBrowser(player, request.page(), request.filter()));
            case CLEAR_SEARCH -> { sounds.clearSearch(player); openKitBrowser(player, 0, ""); }
            case PREVIOUS_PAGE -> { sounds.previousPage(player); openKitBrowser(player, request.page() - 1, request.filter()); }
            case NEXT_PAGE -> { sounds.nextPage(player); openKitBrowser(player, request.page() + 1, request.filter()); }
            default -> { }
        }
    }

    private void openKitEditor(Player player, String name, int page, String filter) {
        LastStandingKits.Kit kit;
        try {
            kit = kits.get(name);
        } catch (IllegalStateException exception) {
            messages.sendConfigured(player, "kit-load-error");
            sounds.error(player);
            openKitBrowser(player, page, filter);
            return;
        }
        if (kit == null) {
            messages.sendConfigured(player, "editor-entry-missing");
            openKitBrowser(player, page, filter);
            return;
        }
        Inventory inventory = Bukkit.createInventory(new KitEditorHolder(kit.name(), page, filter), 54,
                GuiTitles.smallCaps("Kit: " + kit.name()));
        fill(inventory);
        for (int slot = 0; slot < LastStandingKits.SLOT_COUNT; slot++) {
            inventory.setItem(slot, kitSlotItem(player, kit, slot));
        }
        inventory.setItem(44, EditorItemFactory.item(player, Material.WRITABLE_BOOK, "Edit Kit Items", List.of(
                "Top 36 slots: player storage.",
                "Next five: helmet, chestplate, leggings, boots, offhand.",
                "Hold an item on your cursor, then left-click a slot.",
                "Right-click a slot to clear it.")));
        inventory.setItem(49, EditorItemFactory.back());
        inventory.setItem(53, button(player, Material.LAVA_BUCKET, "Delete Kit", List.of(
                "Permanently removes this kit."), "delete kit"));
        player.openInventory(inventory);
    }

    private ItemStack kitSlotItem(Player player, LastStandingKits.Kit kit, int slot) {
        ItemStack item = kit.item(slot);
        if (item != null) {
            return DialogIcons.forViewer(player, item);
        }
        String label = slot < 9 ? "Hotbar " + (slot + 1)
                : slot < 36 ? "Inventory " + (slot - 8)
                : switch (slot) {
                    case 36 -> "Helmet";
                    case 37 -> "Chestplate";
                    case 38 -> "Leggings";
                    case 39 -> "Boots";
                    default -> "Offhand";
                };
        return EditorItemFactory.item(player, Material.LIGHT_GRAY_STAINED_GLASS_PANE, label,
                List.of("Left-click with an item on your cursor to set.", "Right-click to clear."));
    }

    private void handleKitEditor(Player player, KitEditorHolder holder, int slot, ClickType clickType,
                                 Inventory inventory) {
        if (slot == 49) {
            sounds.back(player);
            openKitBrowser(player, holder.page, holder.filter);
            return;
        }
        if (slot == 53) {
            EditorDialogInputs.openConfirmationFromInventory(plugin, core.inventoryCloseSuppressor(),
                    core.dialogService(), player,
                    new ConfirmationDialogRequest("Delete Kit",
                            messages.render("kit-delete-confirm", "Delete this kit permanently?", Map.of("kit", holder.name)),
                            "Delete", "Cancel"),
                    () -> {
                        try {
                            if (kits.delete(holder.name)) {
                                sounds.delete(player);
                                messages.sendConfigured(player, "editor-entry-removed",
                                        FoMessageService.placeholders("entry", holder.name));
                            } else {
                                messages.sendConfigured(player, "editor-entry-missing");
                            }
                        } catch (Exception exception) {
                            kitSaveFailed(player, exception);
                        }
                        openKitBrowser(player, holder.page, holder.filter);
                    },
                    () -> openKitEditor(player, holder.name, holder.page, holder.filter));
            return;
        }
        if (slot < 0 || slot >= LastStandingKits.SLOT_COUNT) {
            return;
        }
        if (clickType != ClickType.LEFT && clickType != ClickType.RIGHT) {
            return;
        }
        if (clickType == ClickType.LEFT && CursorItemEditor.cloneCursorItem(player).isEmpty()) {
            sounds.addItemError(player);
            messages.sendConfigured(player, "kit-editor-hint");
            return;
        }
        ItemStack item = clickType == ClickType.RIGHT ? null : CursorItemEditor.cloneCursorItem(player).orElse(null);
        try {
            if (!kits.setItem(holder.name, slot, item)) {
                messages.sendConfigured(player, "editor-entry-missing");
                openKitBrowser(player, holder.page, holder.filter);
                return;
            }
            inventory.setItem(slot, kitSlotItem(player, kits.get(holder.name), slot));
            if (item == null) {
                sounds.delete(player);
            } else {
                sounds.addItem(player);
            }
        } catch (Exception exception) {
            kitSaveFailed(player, exception);
        }
    }

    private void kitSaveFailed(Player player, Exception exception) {
        sounds.error(player);
        messages.sendConfigured(player, "kit-save-error", FoMessageService.placeholders(
                "error", exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage()));
    }

    private void prompt(Player player, Prompt prompt, String title, String initial) {
        prompt(player, prompt, title, initial, () -> openMain(player));
    }

    private void prompt(Player player, Prompt prompt, String title, String initial, Runnable returnTo) {
        boolean rewardCommand = prompt == Prompt.REWARD;
        boolean blacklistName = prompt == Prompt.BLACKLIST;
        boolean kitName = prompt == Prompt.KIT_NAME;
        EditorDialogInputs.openTextFromInventory(
                plugin,
                core.inventoryCloseSuppressor(),
                core.dialogService(),
                player,
                new TextDialogRequest(title,
                        messages.render(kitName ? "editor-dialog-kit-description"
                                        : blacklistName ? "editor-dialog-blacklist-description"
                                        : rewardCommand ? "editor-dialog-reward-description" : "editor-dialog-description",
                                kitName ? "Create a named event kit."
                                        : blacklistName ? "Enter the player name to blacklist from the event."
                                        : rewardCommand ? "Runs from the server console when that placement is earned."
                                        : "Edit Daily Last One Standing settings.", Map.of()),
                        messages.render(kitName ? "editor-dialog-kit-label"
                                        : blacklistName ? "editor-dialog-blacklist-label"
                                        : rewardCommand ? "editor-dialog-reward-label" : "editor-dialog-label",
                                kitName ? "Kit name" : blacklistName ? "Player IGN" : rewardCommand ? "Console command" : "Value", Map.of()), initial,
                        messages.render(kitName ? "editor-dialog-kit-hint"
                                        : blacklistName ? "editor-dialog-blacklist-hint"
                                        : rewardCommand ? "editor-dialog-reward-hint" : "editor-dialog-hint",
                                kitName ? "Letters, numbers, spaces, _ or -; or cancel"
                                        : blacklistName ? "Type a player name or cancel"
                                        : rewardCommand ? "Example: coins give %player% 1000" : "Type a value or cancel", Map.of()),
                        messages.render("editor-dialog-save", "Save", Map.of()),
                        messages.render("editor-dialog-cancel", "Cancel", Map.of())),
                input -> handlePrompt(player, prompt, input, returnTo),
                () -> cancelPrompt(player, returnTo));
    }

    private void handlePrompt(Player player, Prompt prompt, String raw, Runnable returnTo) {
        String input = raw == null ? "" : raw.trim();
        if (input.equalsIgnoreCase("cancel")) {
            cancelPrompt(player, returnTo);
            return;
        }
        try {
            switch (prompt) {
                case TIME -> { LocalTime.parse(input); save("schedule.time", input); finishSetting(player, "schedule time"); }
                case TIMEZONE -> { ZoneId.of(input); save("schedule.timezone", input); finishSetting(player, "schedule timezone"); }
                case MAXIMUM -> {
                    saveInteger("players.maximum", input, manager.settings().minimumPlayers(), 1000);
                    finishSetting(player, "maximum players");
                }
                case MINIMUM -> {
                    saveInteger("players.minimum", input, 2, manager.settings().maximumPlayers());
                    finishSetting(player, "minimum players");
                }
                case REGISTRATION -> { saveInteger("schedule.registration-minutes", input,
                        manager.settings().registrationBossBarEnabled() ? 5 : 1, 1440); finishSetting(player, "registration duration"); }
                case RADIUS -> { saveDouble("arena.radius", input, 5.0, 100000.0); finishSetting(player, "arena radius"); }
                case SHRINK_SPEED -> { saveDouble("arena.border.shrink-speed", input, 0.01, 100000.0); finishSetting(player, "border shrink speed"); }
                case SEARCH -> openEntries(player, searchKinds.remove(player.getUniqueId()), 0, input);
                case KIT_SEARCH -> openKitBrowser(player, 0, input);
                case KIT_NAME -> createKit(player, input);
                case BLOCKED -> addEntry(player, EntryKind.BLOCKED, EventSettings.normalizeCommand(input));
                case BLACKLIST -> addEntry(player, EntryKind.BLACKLIST, input);
                case REWARD -> addEntry(player, rewardPromptKinds.remove(player.getUniqueId()), input);
            }
        } catch (Exception exception) {
            messages.sendConfigured(player, "editor-invalid", FoMessageService.placeholders("reason", "Use a valid value."));
            cancelPrompt(player, returnTo);
        }
    }

    private void cancelPrompt(Player player, Runnable returnTo) {
        rewardPromptKinds.remove(player.getUniqueId());
        searchKinds.remove(player.getUniqueId());
        returnTo.run();
    }

    private void createKit(Player player, String name) {
        if (kits.names().size() >= LastStandingKits.MAX_KITS) {
            sounds.error(player);
            messages.sendConfigured(player, "kit-limit");
            openKitBrowser(player, 0, "");
            return;
        }
        if (!LastStandingKits.validName(name)) {
            sounds.error(player);
            messages.sendConfigured(player, "kit-invalid-name");
            openKitBrowser(player, 0, "");
            return;
        }
        if (kits.existingName(name) != null) {
            sounds.error(player);
            messages.sendConfigured(player, "editor-entry-exists");
            openKitBrowser(player, 0, "");
            return;
        }
        try {
            if (!kits.create(name)) {
                messages.sendConfigured(player, "editor-entry-exists");
                openKitBrowser(player, 0, "");
                return;
            }
            sounds.add(player);
            messages.sendConfigured(player, "editor-entry-added", FoMessageService.placeholders("entry", name));
            openKitEditor(player, name, 0, "");
        } catch (Exception exception) {
            kitSaveFailed(player, exception);
            openKitBrowser(player, 0, "");
        }
    }

    private void addEntry(Player player, EntryKind kind, String value) {
        if (kind == null) {
            kind = EntryKind.FIRST;
        }
        if (value == null || value.isBlank() || (kind == EntryKind.BLOCKED && value.equals("laststanding"))) {
            messages.sendConfigured(player, "editor-invalid", FoMessageService.placeholders(
                    "reason", "Entry cannot be empty or block /laststanding."));
            openEntries(player, kind, 0, "");
            return;
        }
        List<String> current = values(kind);
        if (current.stream().anyMatch(existing -> existing.equalsIgnoreCase(value))) {
            messages.sendConfigured(player, "editor-entry-exists");
            openEntries(player, kind, 0, "");
            return;
        }
        if (kind == EntryKind.BLACKLIST) {
            if (!manager.addBlacklistedPlayer(value)) {
                messages.sendConfigured(player, "editor-entry-exists");
                openEntries(player, kind, 0, "");
                return;
            }
        } else {
            current = new ArrayList<>(current);
            current.add(value);
            plugin.getConfig().set(configPath(kind), current);
            saveAndReload();
        }
        messages.sendConfigured(player, "editor-entry-added", FoMessageService.placeholders("entry", value));
        openEntries(player, kind, 0, "");
    }

    private boolean removeEntry(EntryKind kind, String value) {
        if (kind == EntryKind.BLACKLIST) {
            return manager.removeBlacklistedPlayer(value);
        }
        List<String> current = new ArrayList<>(values(kind));
        if (!current.removeIf(existing -> existing.equalsIgnoreCase(value))) {
            return false;
        }
        plugin.getConfig().set(configPath(kind), current);
        saveAndReload();
        return true;
    }

    private List<String> values(EntryKind kind) {
        return switch (kind) {
            case BLOCKED -> new ArrayList<>(manager.settings().blockedCommands());
            case BLACKLIST -> new ArrayList<>(manager.settings().blacklistedPlayers());
            case FIRST -> manager.settings().firstRewards();
            case SECOND -> manager.settings().secondRewards();
            case THIRD -> manager.settings().thirdRewards();
        };
    }

    private String configPath(EntryKind kind) {
        return switch (kind) {
            case BLOCKED -> "rules.blocked-commands";
            case BLACKLIST -> "players.blacklist";
            case FIRST -> "rewards.first";
            case SECOND -> "rewards.second";
            case THIRD -> "rewards.third";
        };
    }

    private String rewardPlacementName(EntryKind kind) {
        return switch (kind) {
            case FIRST -> "First Place";
            case SECOND -> "Second Place";
            case THIRD -> "Third Place";
            case BLOCKED -> "Blocked";
            case BLACKLIST -> "Player Blacklist";
        };
    }

    private void saveCenter(Player player) {
        manager.setArenaCenter(player);
        openMain(player);
    }

    private void toggleBuilding(Player player) {
        plugin.getConfig().set("arena.building-enabled", !manager.settings().buildingEnabled());
        saveAndReload();
        messages.sendConfigured(player, "editor-saved", FoMessageService.placeholders("setting", "building"));
        openMain(player);
    }

    private void toggleSchedule(Player player) {
        plugin.getConfig().set("schedule.enabled", !manager.settings().enabled());
        saveAndReload();
        messages.sendConfigured(player, "editor-saved", FoMessageService.placeholders("setting", "daily event"));
        openMain(player);
    }

    private void toggleRollback(Player player) {
        plugin.getConfig().set("arena.rollback", !manager.settings().rollback());
        saveAndReload();
        messages.sendConfigured(player, "editor-saved", FoMessageService.placeholders("setting", "rollback"));
        openMain(player);
    }

    private void togglePortalBlocking(Player player) {
        plugin.getConfig().set("rules.prevent-portals", !manager.settings().preventPortals());
        saveAndReload();
        messages.sendConfigured(player, "editor-saved", FoMessageService.placeholders("setting", "portal blocking"));
        openMain(player);
    }

    private void toggleCountdownBossBar(Player player) {
        plugin.getConfig().set("bossbar.enabled", !manager.settings().registrationBossBarEnabled());
        EventSettings.ensureBossBarRegistrationDuration(plugin.getConfig());
        saveAndReload();
        messages.sendConfigured(player, "editor-saved", FoMessageService.placeholders("setting", "countdown boss bar"));
        openMain(player);
    }

    private void toggleInventoryMode(Player player) {
        InventoryMode next = manager.settings().inventoryMode() == InventoryMode.OWN_INVENTORY
                ? InventoryMode.RANDOM_KIT : InventoryMode.OWN_INVENTORY;
        plugin.getConfig().set("players.inventory-mode", next.configValue());
        saveAndReload();
        sounds.cycle(player);
        messages.sendConfigured(player, "editor-saved", FoMessageService.placeholders("setting", "inventory mode"));
        openMain(player);
    }

    private void saveInteger(String path, String input, int minimum, int maximum) {
        int value = Integer.parseInt(input);
        if (value < minimum || value > maximum) throw new IllegalArgumentException("out of range");
        save(path, value);
    }

    private void saveDouble(String path, String input, double minimum, double maximum) {
        double value = Double.parseDouble(input);
        if (value < minimum || value > maximum) throw new IllegalArgumentException("out of range");
        save(path, value);
    }

    private void save(String path, Object value) {
        plugin.getConfig().set(path, value);
        saveAndReload();
    }

    private void finishSetting(Player player, String label) {
        messages.sendConfigured(player, "editor-saved", FoMessageService.placeholders("setting", label));
        openMain(player);
    }

    private void saveAndReload() {
        plugin.saveConfig();
        plugin.reloadConfig();
        manager.reloadSettings();
    }

    private void fill(Inventory inventory) {
        for (int slot = 0; slot < inventory.getSize(); slot++) inventory.setItem(slot, EditorItemFactory.filler());
    }

    private ItemStack button(Player player, Material material, String label, List<String> information, String action) {
        return EditorItemFactory.button(player, material, label, information, action);
    }

    private String state(boolean value) {
        return value ? "ON" : "OFF";
    }

    private enum Prompt { TIME, TIMEZONE, MAXIMUM, MINIMUM, REGISTRATION, RADIUS, SHRINK_SPEED, SEARCH, KIT_SEARCH, KIT_NAME, BLOCKED, BLACKLIST, REWARD }
    private enum EntryKind { BLOCKED, BLACKLIST, FIRST, SECOND, THIRD }
    private enum EditorPage { MAIN, REWARDS }
    private record BrowserContext(EntryKind kind) { }
    private record KitBrowserContext() { }

    private static final class KitEditorHolder implements InventoryHolder {
        private final String name;
        private final int page;
        private final String filter;

        private KitEditorHolder(String name, int page, String filter) {
            this.name = name;
            this.page = page;
            this.filter = filter;
        }

        @Override
        public Inventory getInventory() { return null; }
    }

    private static final class EditorHolder implements InventoryHolder {
        private final EditorPage page;

        private EditorHolder(EditorPage page) { this.page = page; }

        @Override
        public Inventory getInventory() { return null; }
    }
}
