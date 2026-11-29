package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.core.audio.classpath.AllocatingHalfGainProcessor;
import com.benesquivelmusic.daw.core.audio.classpath.HalfGainProcessor;
import com.benesquivelmusic.daw.core.audio.classpath.InsertChainEditAllocationMain;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.benesquivelmusic.daw.core.audio.classpath.InsertChainEditAllocationMain.MIN_WINDOW_BLOCKS;
import static com.benesquivelmusic.daw.core.audio.classpath.InsertChainEditAllocationMain.MIN_WINDOW_EDIT_CYCLES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A channel's prepared effects chain renders without allocating on the render
 * thread while another thread adds, moves, bypasses, re-enables and removes
 * one of its inserts: the render thread allocates exactly nothing over at
 * least {@value InsertChainEditAllocationMain#MIN_WINDOW_BLOCKS} checked
 * blocks, while the editing thread completes at least
 * {@value InsertChainEditAllocationMain#MIN_WINDOW_EDIT_CYCLES} cycles of
 * those edits. The measurement runs in a JVM of its own under {@code -Xint}
 * ({@link InsertChainEditAllocationMain} says why), on this JVM's JDK and
 * module path, with only that program and its fixtures on the class path,
 * this JVM's environment less the launcher's option variables
 * ({@code JAVA_TOOL_OPTIONS}, {@code JDK_JAVA_OPTIONS}, {@code _JAVA_OPTIONS}),
 * and the VM's own log on standard error, so that standard output holds only
 * the program's lines; the test reads what it printed. A channel with an
 * insert that allocates on every block is measured the same way, to show the
 * method reports an allocation.
 */
@Tag("slow")
class InsertChainEditRealtimeTest {

    /** The environment variables the launcher reads options from; the child gets none of them. */
    private static final List<String> LAUNCHER_OPTION_VARIABLES =
            List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS");

    private static Measurement measurement;

    @BeforeAll
    static void measureInAnInterpretedJvm(@TempDir Path tempDir) throws Exception {
        Path classPath = tempDir.resolve("classes");
        for (Class<?> member : InsertChainEditAllocationMain.class.getNestMembers()) {
            copyOfClass(member, classPath);
        }
        copyOfClass(HalfGainProcessor.class, classPath);
        copyOfClass(AllocatingHalfGainProcessor.class, classPath);
        String modulePath = System.getProperty("jdk.module.path");
        assertThat(modulePath).as("this JVM runs daw.core on the module path").isNotBlank();
        Path stdout = tempDir.resolve("stdout.txt");
        Path stderr = tempDir.resolve("stderr.txt");
        ProcessBuilder builder = new ProcessBuilder(
                javaLauncher().toString(),
                "-Xint",
                // The VM logs to standard output by default; the strict parse reads only the program's lines.
                "-Xlog:disable", "-Xlog:all=warning:stderr",
                "--module-path", modulePath,
                "--add-modules", "daw.core",
                "-cp", classPath.toString(),
                InsertChainEditAllocationMain.class.getName())
                .directory(tempDir.toFile())
                .redirectOutput(stdout.toFile())
                .redirectError(stderr.toFile());
        Map<String, String> environment = builder.environment();
        LAUNCHER_OPTION_VARIABLES.forEach(environment::remove);

        Process child = builder.start();
        boolean exited;
        try {
            exited = child.waitFor(120, TimeUnit.SECONDS);
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
        }

        String printed = Files.readString(stdout);
        String failure = Files.readString(stderr);
        assertThat(exited).as("the program ends; it printed:%n%s%n%s", printed, failure).isTrue();
        assertThat(child.exitValue()).as("the program ran to its end; it printed:%n%s%nits standard error:%n%s",
                printed, failure).isZero();
        measurement = Measurement.parse(printed, failure);
    }

    @Test
    void theRenderThreadAllocatesNothingWhileInsertsAreAddedMovedBypassedAndRemoved() {
        assumeTrue(measurement.supported(), "the JVM cannot measure a thread's allocation");

        Window chain = measurement.window("chain");
        assertTheWindowOverlapsTheEdits(chain);
        assertThat(chain.allocatedBytes()).as("the render thread's allocation; it printed:%n%s",
                measurement.printed()).isZero();
    }

    @Test
    void theMeasurementReportsAnInsertThatAllocates() {
        assumeTrue(measurement.supported(), "the JVM cannot measure a thread's allocation");

        Window fixture = measurement.window("fixture");
        assertTheWindowOverlapsTheEdits(fixture);
        assertThat(fixture.allocatedBytes()).as("an insert that allocates on every block is reported")
                .isPositive();
    }

    private static void assertTheWindowOverlapsTheEdits(Window window) {
        assertThat(window.blocks()).as("the blocks rendered in the window; it printed:%n%s", measurement.printed())
                .isGreaterThanOrEqualTo(MIN_WINDOW_BLOCKS);
        assertThat(window.editCycles()).as("the edit cycles completed in the window; it printed:%n%s",
                measurement.printed()).isGreaterThanOrEqualTo(MIN_WINDOW_EDIT_CYCLES);
    }

    /** Copies {@code type}'s class file under {@code directory}, as a class path root holding it. */
    private static void copyOfClass(Class<?> type, Path directory) throws IOException {
        String entry = type.getName().replace('.', '/') + ".class";
        Path target = directory.resolve(entry);
        Files.createDirectories(target.getParent());
        try (InputStream bytes = type.getResourceAsStream("/" + entry)) {
            if (bytes == null) {
                throw new IOException("the class file of " + type.getName() + " is not readable");
            }
            Files.copy(bytes, target);
        }
    }

    /** The {@code java} launcher of the JDK this JVM runs on — never one found on the PATH. */
    private static Path javaLauncher() {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path windows = bin.resolve("java.exe");
        Path launcher = Files.isRegularFile(windows) ? windows : bin.resolve("java");
        assertThat(launcher).as("the launcher of this JVM's own JDK").isRegularFile();
        return launcher;
    }

    private record Window(long allocatedBytes, long blocks, long editCycles) {
    }

    /** What the program printed, read line by line; a line it does not define fails the test. */
    private record Measurement(String printed, boolean supported, Map<String, Window> windows) {

        Window window(String kind) {
            Window window = windows.get(kind);
            assertThat(window).as("the %s window was measured; it printed:%n%s", kind, printed).isNotNull();
            return window;
        }

        static Measurement parse(String printed, String failure) {
            List<String> lines = printed.lines().toList();
            if (lines.isEmpty() || !lines.getFirst().startsWith("supported\t")) {
                fail("the program printed no support line; it printed:%n%s%nits standard error:%n%s",
                        printed, failure);
            }
            boolean supported = Boolean.parseBoolean(lines.getFirst().substring("supported\t".length()));
            Map<String, Window> windows = new LinkedHashMap<>();
            for (String line : lines.subList(1, lines.size())) {
                String[] fields = line.split("\t");
                if (fields.length != 4 || !List.of("chain", "fixture").contains(fields[0])) {
                    fail("an unexpected line %s; it printed:%n%s", line, printed);
                }
                Window window = new Window(Long.parseLong(fields[1]), Long.parseLong(fields[2]),
                        Long.parseLong(fields[3]));
                if (windows.put(fields[0], window) != null) {
                    fail("the %s window measured twice; it printed:%n%s", fields[0], printed);
                }
            }
            return new Measurement(printed, supported, windows);
        }
    }
}
