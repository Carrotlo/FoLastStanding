package me.foesio.foLastStanding;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import me.foesio.core.FoCoreContext;
import me.foesio.core.gui.publicgui.GuiLoadReport;
import me.foesio.core.gui.publicgui.PublicGuiClick;
import me.foesio.core.gui.publicgui.PublicGuiContract;
import me.foesio.core.gui.publicgui.PublicGuiRenderInput;
import me.foesio.core.gui.publicgui.PublicGuiService;
import me.foesio.core.message.FoMessageService;
import me.foesio.core.sound.FoSoundService;
import org.bukkit.entity.Player;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import me.foesio.core.gui.publicgui.PublicGuiInventoryHolder;

/** Player-facing kit choice and read-only preview, rendered by FoPluginCore. */
final class KitSelectionMenu implements AutoCloseable, Listener {

    private static final String SELECTOR = "laststanding.kit-selection";
    private static final String PREVIEW = "laststanding.kit-preview";
    private static final String ENTRY = "command:/laststanding join";
    private static final List<String> BUTTONS = List.of("kit_one", "kit_two", "kit_three");

    private final JavaPlugin plugin;
    private final LastStandingEventManager manager;
    private final LastStandingKits kits;
    private final FoMessageService messages;
    private final FoSoundService sounds;
    private final PublicGuiService guis;
    private final Map<UUID, List<String>> displayed = new HashMap<>();

    KitSelectionMenu(JavaPlugin plugin, FoCoreContext core, LastStandingEventManager manager,
                     LastStandingKits kits, FoMessageService messages, FoSoundService sounds) {
        this.plugin = plugin;
        this.manager = manager;
        this.kits = kits;
        this.messages = messages;
        this.sounds = sounds;
        this.guis = core.createPublicGuis()
                .menu(SELECTOR, new File(plugin.getDataFolder(), "guis/kit-selection.yml").toPath(),
                        new PublicGuiContract(java.util.Set.of("kit.select", "kit.preview"), Map.of(),
                                java.util.Set.copyOf(BUTTONS), PublicGuiContract.InteractionMode.CORE))
                .menu(PREVIEW, new File(plugin.getDataFolder(), "guis/kit-preview.yml").toPath(),
                        new PublicGuiContract(java.util.Set.of("kit.back"), Map.of(),
                                java.util.Set.of("kit"), PublicGuiContract.InteractionMode.CORE))
                .requireButton(SELECTOR, "kit_one")
                .requireButton(SELECTOR, "kit_two")
                .requireButton(SELECTOR, "kit_three")
                .requireButtonState(SELECTOR, "kit_one", "selected")
                .requireButtonState(SELECTOR, "kit_one", "empty")
                .requireButtonState(SELECTOR, "kit_two", "selected")
                .requireButtonState(SELECTOR, "kit_two", "empty")
                .requireButtonState(SELECTOR, "kit_three", "selected")
                .requireButtonState(SELECTOR, "kit_three", "empty")
                .requireButton(PREVIEW, "back")
                .requireEntry(PREVIEW, "items", LastStandingKits.SLOT_COUNT)
                .action("kit.select", this::select)
                .action("kit.preview", this::preview)
                .action("kit.back", click -> openSelection(click.player()))
                .navigation("kit.preview", PREVIEW)
                .entryPoint(ENTRY, SELECTOR);
    }

    void start() {
        installNewDefaults();
        guis.start();
        guis.reload();
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    void reload() {
        GuiLoadReport report = guis.reload();
        if (!report.successful()) {
            throw new IllegalStateException("Kit GUI files are invalid; previous working menus remain active");
        }
    }

    boolean ready() {
        return guis.snapshot() != null;
    }

    void openSelection(Player player) {
        openSelection(player, true);
    }

    private void openSelection(Player player, boolean playSound) {
        if (!manager.isQueued(player.getUniqueId())) {
            player.closeInventory();
            return;
        }
        if (!ready()) {
            messages.sendConfigured(player, "queue-kit-menu-unavailable");
            return;
        }
        List<LastStandingKits.Kit> choices = kits.usable();
        List<String> names = new ArrayList<>(choices.size());
        Map<String, String> placeholders = new LinkedHashMap<>();
        Map<String, String> states = new LinkedHashMap<>();
        String selected = manager.selectedKit(player.getUniqueId());
        for (int index = 0; index < BUTTONS.size(); index++) {
            String button = BUTTONS.get(index);
            if (index < choices.size()) {
                String name = choices.get(index).name();
                names.add(name);
                placeholders.put(button, name.toUpperCase(java.util.Locale.ROOT));
                if (name.equalsIgnoreCase(selected)) {
                    states.put(button, "selected");
                }
            } else {
                placeholders.put(button, "");
                states.put(button, "empty");
            }
        }
        try {
            guis.openEntryPoint(player, ENTRY, new PublicGuiRenderInput(placeholders, states, Map.of(), Map.of()));
            displayed.put(player.getUniqueId(), List.copyOf(names));
            if (playSound) {
                sounds.play(player, "kit.open");
            }
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("Could not open kit selector for " + player.getName() + ": " + exception.getMessage());
            messages.sendConfigured(player, "queue-kit-menu-unavailable");
        }
    }

    private void select(PublicGuiClick click) {
        String name = displayedKit(click);
        if (name == null) {
            openSelection(click.player(), false);
            return;
        }
        if (manager.selectKit(click.player(), name)) {
            sounds.play(click.player(), "kit.select");
            openSelection(click.player(), false);
        } else {
            messages.sendConfigured(click.player(), "queue-kit-no-longer-available");
            openSelection(click.player(), false);
        }
    }

    private void preview(PublicGuiClick click) {
        String name = displayedKit(click);
        if (name == null || !manager.isQueued(click.player().getUniqueId())) {
            openSelection(click.player());
            return;
        }
        LastStandingKits.Kit kit;
        try {
            kit = kits.get(name);
        } catch (RuntimeException exception) {
            kit = null;
        }
        if (kit == null || kits.usable().stream().noneMatch(choice -> choice.name().equalsIgnoreCase(name))) {
            messages.sendConfigured(click.player(), "queue-kit-no-longer-available");
            openSelection(click.player());
            return;
        }
        Map<Integer, PublicGuiRenderInput.EntryValue> items = new LinkedHashMap<>();
        List<Integer> previewSlots = guis.snapshot().require(PREVIEW).entries().get("items").slots();
        for (int slot = 0; slot < LastStandingKits.SLOT_COUNT; slot++) {
            ItemStack item = kit.item(slot);
            if (item != null) {
                items.put(previewSlots.get(slot),
                        new PublicGuiRenderInput.EntryValue("slot-" + slot, item, Map.of()));
            }
        }
        try {
            guis.open(click.player(), PREVIEW, new PublicGuiRenderInput(
                    Map.of("kit", kit.name()), Map.of(), Map.of(), Map.of("items", items)));
            sounds.play(click.player(), "kit.preview");
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("Could not open kit preview for " + click.player().getName() + ": " + exception.getMessage());
            messages.sendConfigured(click.player(), "queue-kit-menu-unavailable");
        }
    }

    private String displayedKit(PublicGuiClick click) {
        int index = BUTTONS.indexOf(click.buttonId());
        List<String> names = displayed.getOrDefault(click.player().getUniqueId(), List.of());
        return index >= 0 && index < names.size() ? names.get(index) : null;
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof PublicGuiInventoryHolder holder
                && SELECTOR.equals(holder.frame().definition().menuId())) {
            displayed.remove(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        displayed.remove(event.getPlayer().getUniqueId());
    }

    private void installNewDefaults() {
        // These menus had no prior installed owner files. A marker prevents a later
        // deliberate deletion from silently recreating English defaults.
        if (plugin.getConfig().isSet("kit-gui-install-version")) {
            return;
        }
        File directory = new File(plugin.getDataFolder(), "guis");
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IllegalStateException("Could not create guis folder");
        }
        for (String name : List.of("kit-selection.yml", "kit-preview.yml")) {
            if (!new File(directory, name).exists()) {
                plugin.saveResource("guis/" + name, false);
            }
        }
        plugin.getConfig().set("kit-gui-install-version", 1);
        plugin.saveConfig();
    }

    @Override
    public void close() {
        HandlerList.unregisterAll(this);
        guis.close();
        displayed.clear();
    }
}
