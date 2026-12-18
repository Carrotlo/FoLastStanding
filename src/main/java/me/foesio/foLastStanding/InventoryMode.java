package me.foesio.foLastStanding;

import java.util.Locale;

enum InventoryMode {
    OWN_INVENTORY("own-inventory"),
    RANDOM_KIT("random-kit");

    private final String configValue;

    InventoryMode(String configValue) {
        this.configValue = configValue;
    }

    String configValue() {
        return configValue;
    }

    static InventoryMode parse(String value) {
        return value != null && value.trim().toLowerCase(Locale.ROOT).equals(RANDOM_KIT.configValue)
                ? RANDOM_KIT : OWN_INVENTORY;
    }
}
