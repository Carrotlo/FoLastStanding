package me.foesio.foLastStanding;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import me.foesio.core.message.FoMessageService;
import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.Bukkit;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.entity.Player;

/** Viewer-aware registration bar with a legacy-safe Spigot fallback. */
final class RegistrationBossBar {

    private static final String PATH = "bossbar.registration";
    private static final String FALLBACK = ":clock: Event starts in {time} • /laststanding join";
    private static final int DISPLAY_SECONDS = 300;

    private final FoMessageService messages;
    private final Map<UUID, Entry> entries = new HashMap<>();

    RegistrationBossBar(FoMessageService messages) {
        this.messages = messages;
    }

    void update(long remainingSeconds) {
        if (remainingSeconds <= 0 || remainingSeconds > DISPLAY_SECONDS) {
            hideAll();
            return;
        }

        String time = String.format(java.util.Locale.ROOT, "%02d:%02d",
                remainingSeconds / 60, remainingSeconds % 60);
        Map<String, String> placeholders = FoMessageService.placeholders("time", time);
        float progress = Math.max(0.0f, Math.min(1.0f, remainingSeconds / (float) DISPLAY_SECONDS));

        Iterator<Map.Entry<UUID, Entry>> iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Entry> existing = iterator.next();
            Player current = Bukkit.getPlayer(existing.getKey());
            if (current == null || !current.isOnline() || current != existing.getValue().player()) {
                hideSafely(existing.getValue());
                iterator.remove();
            }
        }

        for (Player player : Bukkit.getOnlinePlayers()) {
            Entry entry = entries.get(player.getUniqueId());
            try {
                if (entry == null) {
                    try {
                        entry = PaperEntry.create(player, messages, placeholders, progress);
                    } catch (LinkageError ignored) {
                        entry = null;
                    }
                    if (entry == null) {
                        entry = LegacyEntry.create(player, messages, placeholders, progress);
                    }
                    entries.put(player.getUniqueId(), entry);
                } else {
                    entry.update(messages, placeholders, progress);
                }
            } catch (RuntimeException | LinkageError ignored) {
                if (entry != null) {
                    hideSafely(entry);
                }
                entries.remove(player.getUniqueId());
            }
        }
    }

    void hide(Player player) {
        Entry entry = entries.remove(player.getUniqueId());
        if (entry != null) {
            hideSafely(entry);
        }
    }

    void hideAll() {
        for (Entry entry : entries.values()) {
            hideSafely(entry);
        }
        entries.clear();
    }

    private void hideSafely(Entry entry) {
        try {
            entry.hide();
        } catch (RuntimeException | LinkageError ignored) {
            // A failed viewer must not keep the event countdown running or block other viewers.
        }
    }

    private interface Entry {
        Player player();

        void update(FoMessageService messages, Map<String, String> placeholders, float progress);

        void hide();
    }

    private record PaperEntry(Player player, BossBar bar, Method hideMethod) implements Entry {

        private static Entry create(Player player, FoMessageService messages,
                                    Map<String, String> placeholders, float progress) {
            try {
                Method show = player.getClass().getMethod("showBossBar", BossBar.class);
                Method hide = player.getClass().getMethod("hideBossBar", BossBar.class);
                BossBar bar = BossBar.bossBar(
                        messages.renderComponent(player, PATH, FALLBACK, placeholders),
                        progress, BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
                show.invoke(player, bar);
                return new PaperEntry(player, bar, hide);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return null;
            }
        }

        @Override
        public void update(FoMessageService messages, Map<String, String> placeholders, float progress) {
            bar.name(messages.renderComponent(player, PATH, FALLBACK, placeholders));
            bar.progress(progress);
        }

        @Override
        public void hide() {
            try {
                hideMethod.invoke(player, bar);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // The server also removes a player's boss bars when they disconnect.
            }
        }
    }

    private record LegacyEntry(Player player, org.bukkit.boss.BossBar bar) implements Entry {

        private static Entry create(Player player, FoMessageService messages,
                                    Map<String, String> placeholders, float progress) {
            org.bukkit.boss.BossBar bar = Bukkit.createBossBar(
                    messages.render(PATH, FALLBACK, placeholders), BarColor.GREEN, BarStyle.SOLID);
            bar.setProgress(progress);
            bar.addPlayer(player);
            return new LegacyEntry(player, bar);
        }

        @Override
        public void update(FoMessageService messages, Map<String, String> placeholders, float progress) {
            bar.setTitle(messages.render(PATH, FALLBACK, placeholders));
            bar.setProgress(progress);
        }

        @Override
        public void hide() {
            bar.removeAll();
        }
    }
}
