package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.BrowserPanel.FileNode;

import javafx.scene.control.TreeItem;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The browser's FILES tree is filled from a scan of the home folder that runs
 * on a worker thread: the panel is built without waiting for it, the tree shows
 * a scanning row meanwhile, and the scanned model arrives pruned by the search
 * text of that moment.
 */
@ExtendWith(JavaFxToolkitExtension.class)
class BrowserPanelHomeScanTest {

    private static final String SCANNING_ROW = ResourceBundle
            .getBundle("com.benesquivelmusic.daw.app.i18n.Messages", Locale.ROOT)
            .getString("browser.files.scanning");

    private static final FileNode SCANNED = new FileNode("File System", true, List.of(
            new FileNode("home", true, List.of(
                    new FileNode("Drums", true, List.of(
                            new FileNode("kick.wav", false, List.of()),
                            new FileNode("snare.wav", false, List.of()))),
                    new FileNode("take.wav", false, List.of())))));

    @Test
    void constructingThePanelDoesNotWaitForTheScan() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try {
            BrowserPanel panel = Story307TestSupport.onFx(() -> new BrowserPanel(null, heldSource(release)));

            List<String> whileScanning = Story307TestSupport.onFx(() -> wholeTree(panel));
            assertThat(whileScanning).as("the tree while the scan is held")
                    .containsExactly("File System", "  " + SCANNING_ROW);

            release.countDown();
            List<String> scanned = List.of("File System", "  home", "    Drums", "      kick.wav",
                    "      snare.wav", "    take.wav");
            assertThat(Story307TestSupport.awaitFxValue(() -> wholeTree(panel), scanned, 5, TimeUnit.SECONDS))
                    .as("the tree shows the scanned model, without the scanning row")
                    .isTrue();
        } finally {
            release.countDown();
        }
    }

    @Test
    void theSearchTextTypedDuringTheScanPrunesTheTreeWhenItArrives() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try {
            BrowserPanel panel = Story307TestSupport.onFx(() -> new BrowserPanel(null, heldSource(release)));

            List<String> whileScanning = Story307TestSupport.onFx(() -> {
                panel.getSearchField().setText("kick");
                return wholeTree(panel);
            });
            assertThat(whileScanning).as("the search text leaves the scanning row alone")
                    .containsExactly("File System", "  " + SCANNING_ROW);

            release.countDown();
            List<String> pruned = List.of("File System", "  home", "    Drums", "      kick.wav");
            assertThat(Story307TestSupport.awaitFxValue(() -> visibleRows(panel), pruned, 5, TimeUnit.SECONDS))
                    .as("the arriving tree shows kick.wav in its opened folder, and nothing that does not match")
                    .isTrue();
        } finally {
            release.countDown();
        }
    }

    @Test
    void theScanAsksIsFileOnlyAboutAudioNames(@TempDir Path home) throws Exception {
        Files.createFile(home.resolve("take.wav"));
        Files.createFile(home.resolve("notes.txt"));
        Path drums = Files.createDirectory(home.resolve("Drums"));
        Files.createFile(drums.resolve("kick.wav"));
        Files.createFile(drums.resolve("readme.txt"));
        Files.createDirectory(drums.resolve("loop.wav"));
        List<File> asked = new ArrayList<>();

        FileNode model = BrowserPanel.scanHome(home, entry -> {
            asked.add(entry);
            return entry.isFile();
        });

        String homeName = home.getFileName().toString();
        assertThat(paths("", model)).as("the model holds the home folder, its folder and exactly the audio files")
                .containsExactlyInAnyOrder("File System/", "File System/" + homeName + "/",
                        "File System/" + homeName + "/Drums/", "File System/" + homeName + "/Drums/kick.wav",
                        "File System/" + homeName + "/take.wav");
        assertThat(asked).extracting(File::getName).as("the entries asked whether they are files")
                .containsExactlyInAnyOrder("take.wav", "kick.wav", "loop.wav");
    }

    @Test
    void aSourceThatThrowsEndsTheScanningRowAndIsNotSwallowed() throws Exception {
        IllegalStateException failure = new IllegalStateException("the home folder could not be scanned");
        AtomicReference<String> failedThread = new AtomicReference<>();
        CountDownLatch handled = new CountDownLatch(1);
        Thread.UncaughtExceptionHandler saved = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            if (throwable == failure) {
                failedThread.set(thread.getName());
                handled.countDown();
            } else if (saved != null) {
                saved.uncaughtException(thread, throwable);
            } else {
                throwable.printStackTrace();
            }
        });
        try {
            BrowserPanel panel = Story307TestSupport.onFx(() -> new BrowserPanel(null, () -> {
                throw failure;
            }));

            assertThat(Story307TestSupport.awaitFxValue(() -> wholeTree(panel), List.of("File System"),
                    5, TimeUnit.SECONDS))
                    .as("the scanning row is gone and the tree shows the bare root")
                    .isTrue();
            assertThat(handled.await(5, TimeUnit.SECONDS)).as("the failure reached the default handler").isTrue();
            assertThat(failedThread.get()).as("the thread the failure left").isEqualTo("daw-browser-home-scan");
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(saved);
        }
    }

    private static Supplier<FileNode> heldSource(CountDownLatch release) {
        return () -> {
            try {
                release.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
            return SCANNED;
        };
    }

    /** Every row of the FILES tree, folded or not, indented by depth. */
    private static List<String> wholeTree(BrowserPanel panel) {
        List<String> rows = new ArrayList<>();
        addRows(panel.getFileSystemTree().getRoot(), "", false, rows);
        return rows;
    }

    /** The rows a person sees: children of a folded folder are left out. */
    private static List<String> visibleRows(BrowserPanel panel) {
        List<String> rows = new ArrayList<>();
        addRows(panel.getFileSystemTree().getRoot(), "", true, rows);
        return rows;
    }

    private static void addRows(TreeItem<String> item, String indent, boolean onlyOpened, List<String> rows) {
        rows.add(indent + item.getValue());
        if (onlyOpened && !item.isExpanded()) {
            return;
        }
        for (TreeItem<String> child : item.getChildren()) {
            addRows(child, indent + "  ", onlyOpened, rows);
        }
    }

    private static List<String> paths(String parent, FileNode node) {
        List<String> paths = new ArrayList<>();
        String path = parent + node.name() + (node.directory() ? "/" : "");
        paths.add(path);
        for (FileNode child : node.children()) {
            paths.addAll(paths(path, child));
        }
        return paths;
    }
}
