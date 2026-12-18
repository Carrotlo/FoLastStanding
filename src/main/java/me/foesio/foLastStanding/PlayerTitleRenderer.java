package me.foesio.foLastStanding;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import me.foesio.core.message.FoMessageService;
import net.kyori.adventure.title.Title;
import org.bukkit.entity.Player;

/** Sends sprite-aware titles on Paper while retaining the legacy Spigot fallback. */
final class PlayerTitleRenderer {

    private static final ClassValue<Optional<Method>> SHOW_TITLE = new ClassValue<>() {
        @Override
        protected Optional<Method> computeValue(Class<?> playerClass) {
            try {
                return Optional.of(playerClass.getMethod("showTitle", Title.class));
            } catch (NoSuchMethodException exception) {
                return Optional.empty();
            }
        }
    };

    private PlayerTitleRenderer() {
    }

    static void send(FoMessageService messages, Player player, String path, Map<String, String> placeholders) {
        Optional<Method> method = SHOW_TITLE.get(player.getClass());
        if (method.isPresent()) {
            try {
                method.get().invoke(player, Title.title(
                        messages.renderComponent(player, path + ".title", "", placeholders),
                        messages.renderComponent(player, path + ".subtitle", "", placeholders),
                        Title.Times.times(Duration.ofMillis(500), Duration.ofMillis(3500), Duration.ofSeconds(1))));
                return;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Use the established legacy API below when a Paper implementation rejects the component title.
            }
        }
        player.sendTitle(
                messages.render(path + ".title", "", placeholders),
                messages.render(path + ".subtitle", "", placeholders),
                10, 70, 20);
    }
}
