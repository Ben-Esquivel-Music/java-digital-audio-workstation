package com.benesquivelmusic.daw.app.ui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Failure Surfacing book §6.3, gate 2: no production source of {@code daw-app}
 * uses {@link NotificationManager#noop()}, so no surface the person relies on
 * can be handed a sink that drops its notices. Only test code may use it.
 */
class NoNoopNotificationManagerInProductionTest {

    private static final Pattern NOOP_CALL =
            Pattern.compile("\\bNotificationManager\\s*(?:\\.|::)\\s*noop\\b");
    private static final Pattern NOOP_STATIC_IMPORT =
            Pattern.compile("\\bimport\\s+static\\s+[\\w.]*\\bNotificationManager\\s*\\.\\s*(?:noop|\\*)\\s*;");

    @Test
    void noMainSourceUsesTheNoOpSink() throws IOException {
        Path main = SourceScanSupport.locateDawAppModule().resolve("src/main/java");
        assertThat(main).as("the daw-app main sources").isDirectory();
        List<Path> sources;
        try (Stream<Path> walk = Files.walk(main)) {
            sources = walk.filter(path -> path.toString().endsWith(".java")).toList();
        }
        assertThat(sources).as("non-vacuity: the whole main tree was read").hasSizeGreaterThan(400);

        List<String> offenders = new ArrayList<>();
        for (Path source : sources) {
            if (source.getFileName().toString().equals("NotificationManager.java")) {
                continue;
            }
            if (usesTheNoOpSink(Files.readString(source, StandardCharsets.UTF_8))) {
                offenders.add(main.relativize(source).toString());
            }
        }

        assertThat(offenders).as("production sources that use NotificationManager.noop()").isEmpty();
    }

    @Test
    void thePredicateFindsACallAndIgnoresAMentionInAComment() {
        assertThat(usesTheNoOpSink("class A { NotificationManager sink = NotificationManager.noop(); }")).isTrue();
        assertThat(usesTheNoOpSink("class A { /** Never {@link NotificationManager#noop()}. */ }"
                + " // nor NotificationManager.noop()")).isFalse();
    }

    private static boolean usesTheNoOpSink(String source) {
        String code = SourceScanSupport.stripStringLiterals(SourceScanSupport.stripComments(source));
        return NOOP_CALL.matcher(code).find() || NOOP_STATIC_IMPORT.matcher(code).find();
    }
}
