package me.foesio.foLastStanding;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import me.foesio.core.item.FoItemStacks;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Stores full ItemStacks for the 36 storage, four armor, and offhand kit slots. */
final class LastStandingKits {

    static final int SLOT_COUNT = 41;
    static final int MAX_KITS = 3;
    private final JavaPlugin plugin;
    private final File file;
    private YamlConfiguration yaml = new YamlConfiguration();
    private boolean editable = true;

    LastStandingKits(JavaPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "kits.yml");
    }

    void reload() throws IOException, InvalidConfigurationException {
        YamlConfiguration loaded = new YamlConfiguration();
        try {
            if (file.isFile()) {
                loaded.load(file);
                if (!loaded.contains("kits", true)) {
                    loaded.createSection("kits");
                } else if (!loaded.isConfigurationSection("kits")) {
                    throw new InvalidConfigurationException("kits must be a YAML section");
                }
            } else {
                loaded.createSection("kits");
                write(loaded.saveToString());
            }
            yaml = loaded;
            editable = true;
        } catch (IOException | InvalidConfigurationException exception) {
            editable = false;
            throw exception;
        }
    }

    List<String> names() {
        ConfigurationSection section = yaml.getConfigurationSection("kits");
        return section == null ? List.of() : List.copyOf(section.getKeys(false));
    }

    static boolean validName(String name) {
        return name != null && name.matches("[A-Za-z0-9 _-]{1,32}") && !name.isBlank();
    }

    String existingName(String name) {
        if (name == null) {
            return null;
        }
        for (String current : names()) {
            if (current.equalsIgnoreCase(name.trim())) {
                return current;
            }
        }
        return null;
    }

    boolean create(String rawName) throws IOException {
        String name = rawName == null ? "" : rawName.trim();
        if (!validName(name) || existingName(name) != null || names().size() >= MAX_KITS) {
            return false;
        }
        mutate(() -> yaml.createSection("kits." + name).createSection("items"));
        return true;
    }

    boolean delete(String name) throws IOException {
        String existing = existingName(name);
        if (existing == null) {
            return false;
        }
        mutate(() -> yaml.set("kits." + existing, null));
        return true;
    }

    boolean setItem(String name, int slot, ItemStack item) throws IOException {
        String existing = existingName(name);
        if (existing == null || slot < 0 || slot >= SLOT_COUNT) {
            return false;
        }
        String encoded = item == null || item.getType() == Material.AIR ? null : FoItemStacks.encode(item);
        mutate(() -> yaml.set("kits." + existing + ".items." + slot, encoded));
        return true;
    }

    Kit get(String name) {
        String existing = existingName(name);
        if (existing == null) {
            return null;
        }
        ItemStack[] items = new ItemStack[SLOT_COUNT];
        for (int slot = 0; slot < SLOT_COUNT; slot++) {
            String path = "kits." + existing + ".items." + slot;
            String encoded = yaml.getString(path);
            if (yaml.contains(path, true) && encoded == null) {
                throw new IllegalStateException("Invalid item in kit " + existing + " at slot " + slot);
            }
            if (encoded != null) {
                try {
                    items[slot] = FoItemStacks.decodeOrThrow(encoded);
                } catch (RuntimeException exception) {
                    throw new IllegalStateException("Invalid item in kit " + existing + " at slot " + slot, exception);
                }
            }
        }
        return new Kit(existing, items);
    }

    List<Kit> usable() {
        if (!editable) {
            return List.of();
        }
        List<Kit> result = new ArrayList<>();
        // Preserve any older extra definitions on disk, but only offer three kits in matches.
        for (String name : names().stream().limit(MAX_KITS).toList()) {
            try {
                Kit kit = get(name);
                if (kit != null && kit.itemCount() > 0) {
                    result.add(kit);
                }
            } catch (IllegalStateException exception) {
                plugin.getLogger().warning("Skipping " + name + ": " + exception.getMessage());
            }
        }
        return List.copyOf(result);
    }

    private void mutate(Runnable change) throws IOException {
        if (!editable) {
            throw new IOException("kits.yml could not be loaded; fix it and reload the plugin");
        }
        String previous = yaml.saveToString();
        change.run();
        try {
            write(yaml.saveToString());
        } catch (IOException exception) {
            try {
                yaml.loadFromString(previous);
            } catch (InvalidConfigurationException ignored) {
                // The previous state came from this same YamlConfiguration.
            }
            throw exception;
        }
    }

    private void write(String content) throws IOException {
        Path target = file.toPath();
        Files.createDirectories(target.getParent());
        Path temporary = Files.createTempFile(target.getParent(), "kits-", ".tmp");
        try {
            Files.writeString(temporary, content, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static final class Kit {
        private final String name;
        private final ItemStack[] items;

        private Kit(String name, ItemStack[] items) {
            this.name = name;
            this.items = new ItemStack[SLOT_COUNT];
            for (int slot = 0; slot < SLOT_COUNT; slot++) {
                this.items[slot] = items[slot] == null ? null : items[slot].clone();
            }
        }

        String name() { return name; }

        ItemStack item(int slot) {
            ItemStack item = items[slot];
            return item == null ? null : item.clone();
        }

        int itemCount() {
            int count = 0;
            for (ItemStack item : items) {
                if (item != null && item.getType() != Material.AIR) {
                    count++;
                }
            }
            return count;
        }

        void equip(org.bukkit.entity.Player player) {
            ItemStack[] storage = new ItemStack[36];
            ItemStack[] armor = new ItemStack[4];
            for (int slot = 0; slot < storage.length; slot++) {
                storage[slot] = item(slot);
            }
            // Bukkit armor order is boots, leggings, chestplate, helmet.
            armor[3] = item(36);
            armor[2] = item(37);
            armor[1] = item(38);
            armor[0] = item(39);
            player.getInventory().setStorageContents(storage);
            player.getInventory().setArmorContents(armor);
            player.getInventory().setItemInOffHand(item(40));
            player.setItemOnCursor(null);
            player.updateInventory();
        }
    }
}
