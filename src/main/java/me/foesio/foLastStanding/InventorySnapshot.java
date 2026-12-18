package me.foesio.foLastStanding;

import me.foesio.core.item.FoItemStacks;
import org.bukkit.Material;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** The player's own items, saved before a temporary event kit is equipped. */
final class InventorySnapshot {

    private static final int STORAGE_SIZE = 36;
    private static final int ARMOR_SIZE = 4;

    private final ItemStack[] storage;
    private final ItemStack[] armor;
    private final ItemStack offhand;
    private final ItemStack cursor;

    private InventorySnapshot(ItemStack[] storage, ItemStack[] armor, ItemStack offhand, ItemStack cursor) {
        this.storage = copy(storage, STORAGE_SIZE);
        this.armor = copy(armor, ARMOR_SIZE);
        this.offhand = cloneItem(offhand);
        this.cursor = cloneItem(cursor);
    }

    static InventorySnapshot capture(Player player) {
        return new InventorySnapshot(player.getInventory().getStorageContents(),
                player.getInventory().getArmorContents(), player.getInventory().getItemInOffHand(),
                player.getItemOnCursor());
    }

    static InventorySnapshot decode(String data) throws InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(data);
        if (yaml.getInt("format") != 1) {
            throw new InvalidConfigurationException("Unsupported inventory snapshot format");
        }
        if ((yaml.contains("storage", true) && !yaml.isConfigurationSection("storage"))
                || (yaml.contains("armor", true) && !yaml.isConfigurationSection("armor"))) {
            throw new InvalidConfigurationException("Invalid inventory snapshot slots");
        }
        ItemStack[] storage = new ItemStack[STORAGE_SIZE];
        ItemStack[] armor = new ItemStack[ARMOR_SIZE];
        for (int slot = 0; slot < STORAGE_SIZE; slot++) {
            storage[slot] = decodeItem(yaml, "storage." + slot);
        }
        for (int slot = 0; slot < ARMOR_SIZE; slot++) {
            armor[slot] = decodeItem(yaml, "armor." + slot);
        }
        return new InventorySnapshot(storage, armor, decodeItem(yaml, "offhand"),
                decodeItem(yaml, "cursor"));
    }

    String encode() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("format", 1);
        for (int slot = 0; slot < storage.length; slot++) {
            if (storage[slot] != null) {
                yaml.set("storage." + slot, FoItemStacks.encode(storage[slot]));
            }
        }
        for (int slot = 0; slot < armor.length; slot++) {
            if (armor[slot] != null) {
                yaml.set("armor." + slot, FoItemStacks.encode(armor[slot]));
            }
        }
        if (offhand != null) {
            yaml.set("offhand", FoItemStacks.encode(offhand));
        }
        if (cursor != null) {
            yaml.set("cursor", FoItemStacks.encode(cursor));
        }
        return yaml.saveToString();
    }

    void restore(Player player) {
        player.getInventory().setStorageContents(copy(storage, STORAGE_SIZE));
        player.getInventory().setArmorContents(copy(armor, ARMOR_SIZE));
        player.getInventory().setItemInOffHand(cloneItem(offhand));
        player.setItemOnCursor(cloneItem(cursor));
        player.updateInventory();
    }

    private static ItemStack decodeItem(YamlConfiguration yaml, String path) throws InvalidConfigurationException {
        String encoded = yaml.getString(path);
        if (yaml.contains(path, true) && encoded == null) {
            throw new InvalidConfigurationException("Invalid inventory item at " + path);
        }
        if (encoded == null) {
            return null;
        }
        try {
            return cloneItem(FoItemStacks.decodeOrThrow(encoded));
        } catch (RuntimeException exception) {
            throw new InvalidConfigurationException("Invalid inventory item", exception);
        }
    }

    private static ItemStack[] copy(ItemStack[] source, int size) {
        ItemStack[] result = new ItemStack[size];
        for (int slot = 0; slot < size && slot < source.length; slot++) {
            result[slot] = cloneItem(source[slot]);
        }
        return result;
    }

    private static ItemStack cloneItem(ItemStack item) {
        return item == null || item.getType() == Material.AIR ? null : item.clone();
    }
}
