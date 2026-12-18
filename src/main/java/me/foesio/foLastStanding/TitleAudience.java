package me.foesio.foLastStanding;

import java.util.Locale;

public enum TitleAudience {
    ALL,
    EVENT_WORLD,
    PARTICIPANTS;

    public static TitleAudience parse(String value, TitleAudience fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException exception) {
            return fallback;
        }
    }
}
