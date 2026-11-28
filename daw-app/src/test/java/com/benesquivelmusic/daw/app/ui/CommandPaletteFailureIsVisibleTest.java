package com.benesquivelmusic.daw.app.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static com.benesquivelmusic.daw.app.ui.FailureSpineFixture.awaitOnFx;
import static com.benesquivelmusic.daw.app.ui.FailureSpineFixture.onFx;
import static com.benesquivelmusic.daw.app.ui.FailureSpineFixture.runOnFx;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * A command run from the command palette that throws gives the person one
 * notice that names the command, and is not offered back as a recent one.
 *
 * <p>The palette is the real {@link CommandPaletteView}. The funnel is the
 * production default wiring, {@link FailureSpineFixture#launch}
 * ({@code DawLauncher.prepareLaunch}), with the notification bar of
 * {@link FailureSpineFixture#armOnFx()}.</p>
 */
@ExtendWith(JavaFxToolkitExtension.class)
class CommandPaletteFailureIsVisibleTest {

    @Test
    void aPaletteCommandThatThrowsIsANoticeNamingTheCommandAndIsNotRecent(@TempDir Path settings)
            throws Exception {
        try (FailureSpineFixture spine = FailureSpineFixture.launch(settings)) {
            spine.armOnFx();
            CommandPaletteRecentsStore recents = new CommandPaletteRecentsStore(settings.resolve("recents.json"));
            String label = "Bounce in Place";
            List<CommandPaletteEntry> entries = List.of(CommandPaletteEntry.of("BOUNCE_IN_PLACE", label,
                    "", "", null, () -> {
                        throw new IllegalStateException("palette boom");
                    }));
            CommandPaletteView palette = onFx(() -> {
                CommandPaletteView made = new CommandPaletteView(() -> entries, recents);
                made.refreshFromSupplierForTesting();
                made.searchField().setText("bounce");
                return made;
            });

            runOnFx(palette::invokeSelected);

            awaitOnFx("a notice naming the command", () -> {
                String message = spine.bar().getMessage();
                return message != null && message.contains(label);
            });
            assertThat(recents.load()).as("a command that threw is not recorded as a recent one").isEmpty();
        }
    }
}
