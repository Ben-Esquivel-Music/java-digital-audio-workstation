package com.benesquivelmusic.daw.app.ui.dialogs;

import com.benesquivelmusic.daw.app.ui.SourceScanSupport;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * No dialog that is not a {@link DawgDialog} can trap the person: a source
 * scan of {@code daw-app} and {@code daw-core} main code, comments and string
 * literals stripped, over every construction of a JavaFX {@code Alert},
 * {@code Dialog}, {@code TextInputDialog} or {@code ChoiceDialog} and every
 * class that extends {@code Dialog} or {@code Alert} directly
 * ({@code DawgDialog} and its subclasses close by construction).
 *
 * <p>JavaFX closes a dialog without an answer (Escape, the window's close
 * box, {@code close()}) only when it has exactly one button or a cancel-capable
 * one ({@link DialogDismissibility#isDismissible}). A site that keeps its
 * type's default buttons passes: an {@code Alert} whose type is not
 * {@code NONE} and that passes no {@code ButtonType} to its constructor and
 * changes no button list in its scope, a {@code TextInputDialog} or
 * {@code ChoiceDialog} that changes no button list. An {@code Alert} built
 * with exactly one {@code ButtonType} and no other change passes. Every other
 * site — one that sets its own buttons, an {@code Alert} of type
 * {@code NONE}, a raw {@code Dialog}, which starts with none — must name
 * {@code ButtonType.CANCEL}, {@code CLOSE} or {@code NO}, or
 * {@code ButtonData.CANCEL_CLOSE} or {@code NO}, in its scope: the enclosing
 * method, constructor or initializer of a construction, the whole file of a
 * class.</p>
 *
 * <p>What the scan cannot see: a button list assembled in another member or
 * another file, or held in a variable or an array passed on; a cancel-capable
 * button reached through a static import or a constant of another name; which
 * of several dialogs in one scope a button list or a cancel name belongs to;
 * a button list changed after the dialog shows; an {@code Alert} type held in
 * a variable; a dialog type reached through a subclass of a subclass; a
 * cancel-capable name that appears in the scope without being in the button
 * list, which passes a site that cannot close; a one-button list the site sets
 * itself, which JavaFX closes and the scan flags. A site whose dialog closes
 * though the scan cannot see how goes into {@link #CLOSES_UNSEEN} with its
 * reason, or names a cancel-capable button.</p>
 */
class EveryRawDialogCanBeClosedTest {

    /**
     * Sites ({@code <file>#<member>}) that close under JavaFX's rule though
     * the scan cannot see the cancel-capable button, each with its reason.
     * Never a dialog whose result is {@code Void}.
     */
    private static final Map<String, String> CLOSES_UNSEEN = Map.of();

    private static final String TYPE_ARGUMENTS = "(?:<(?:[^<>;{}()]|<[^<>;{}()]*>)*>)?";
    private static final Pattern CONSTRUCTION = Pattern.compile("\\bnew\\s+(?:\\w+\\s*\\.\\s*)*"
            + "(Alert|Dialog|TextInputDialog|ChoiceDialog)\\s*" + TYPE_ARGUMENTS + "\\s*\\(");
    private static final Pattern SUBCLASS = Pattern.compile(
            "\\bclass\\s+(\\w+)\\s*(?:<[^{]*?>)?\\s+extends\\s+(?:\\w+\\s*\\.\\s*)*(Dialog|Alert)\\b");
    private static final Pattern CANCEL_CAPABLE = Pattern.compile(
            "\\bButtonType\\s*\\.\\s*(?:CANCEL|CLOSE|NO)\\b|\\bButtonData\\s*\\.\\s*(?:CANCEL_CLOSE|NO)\\b");
    private static final Pattern BUTTONS_CHANGED = Pattern.compile("\\bgetButtonTypes\\s*\\(\\s*\\)\\s*\\.\\s*"
            + "(?:add|addAll|setAll|set|clear|remove|removeAll|removeIf|retainAll)\\s*\\(");
    private static final Pattern NONE = Pattern.compile("\\bNONE\\b");
    private static final Pattern SUPER_CALL = Pattern.compile("\\bsuper\\s*\\(");

    @Test
    void everyRawDialogThatSetsItsOwnButtonsNamesACancelCapableOne() throws IOException {
        Path dawApp = SourceScanSupport.locateDawAppModule();
        Map<String, String> files = new TreeMap<>();
        for (Path module : List.of(dawApp, dawApp.resolveSibling("daw-core"))) {
            Path root = module.resolve("src/main/java");
            assertThat(root).as("the scanned source root").isDirectory();
            try (Stream<Path> paths = Files.walk(root)) {
                for (Path file : paths.filter(path -> path.toString().endsWith(".java")).toList()) {
                    String source = Files.readString(file, StandardCharsets.UTF_8);
                    if (source.contains("Alert") || source.contains("Dialog")) {
                        files.put(module.getFileName() + "/" + root.relativize(file).toString().replace('\\', '/'),
                                code(source));
                    }
                }
            }
        }

        Scan scan = Scan.over(files);

        List<Site> trapped = scan.trapped().stream().filter(site -> !CLOSES_UNSEEN.containsKey(site.key())).toList();
        assertThat(trapped).as("a dialog whose own buttons include no cancel answer cannot be closed by Escape or"
                + " its close box; add ButtonType.CANCEL or a ButtonData.CANCEL_CLOSE button").isEmpty();
        assertThat(scan.trapped()).extracting(Site::key).as("every site allowed unseen is one the scan flags")
                .containsAll(CLOSES_UNSEEN.keySet());
        assertThat(scan.trapped()).filteredOn(site -> CLOSES_UNSEEN.containsKey(site.key()))
                .as("a dialog of Void is never allowed unseen").noneMatch(Site::voidResult);
        assertThat(scan.alertSites()).as("non-vacuity: the Alert sites are found").isGreaterThanOrEqualTo(5);
        assertThat(scan.otherSites()).as("non-vacuity: the other raw dialog sites are found")
                .isGreaterThanOrEqualTo(5);
    }

    @Test
    void theRuleFlagsAnAlertOfLabelOnlyButtonsAndAButtonlessDialogAndPassesClosableOnes() {
        String fixture = """
                package fixture;

                final class Fixture {

                    void threeLabelOnlyButtons() {
                        ButtonType resume = new ButtonType("Resume");
                        ButtonType retry = new ButtonType("Retry");
                        ButtonType clear = new ButtonType("Clear");
                        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
                        alert.getButtonTypes().setAll(resume, retry, clear);
                        alert.showAndWait();
                    }

                    void noButtons() {
                        Dialog<Void> dialog = new Dialog<>();
                        dialog.showAndWait();
                    }

                    void aCancelAmongItsOwnButtons() {
                        Alert alert = new Alert(Alert.AlertType.WARNING);
                        alert.getButtonTypes().setAll(new ButtonType("Stop", ButtonBar.ButtonData.LEFT),
                                new ButtonType("Keep", ButtonBar.ButtonData.CANCEL_CLOSE));
                        alert.showAndWait();
                    }

                    void defaultButtons() {
                        new Alert(Alert.AlertType.ERROR, "It failed").showAndWait();
                    }
                }
                """;

        Scan scan = Scan.over(Map.of("Fixture.java", code(fixture)));

        assertThat(scan.trapped()).extracting(Site::member)
                .containsExactlyInAnyOrder("threeLabelOnlyButtons", "noButtons");
        assertThat(scan.alertSites()).isEqualTo(3);
        assertThat(scan.otherSites()).isEqualTo(1);
    }

    private static String code(String source) {
        return SourceScanSupport.stripStringLiterals(SourceScanSupport.stripComments(source));
    }

    /**
     * One dialog site.
     *
     * @param file       the file, from its module
     * @param member     the method, constructor or initializer that builds it, or the class
     * @param what       the construction or the class declaration
     * @param voidResult whether its scope declares a {@code Void} result
     */
    private record Site(String file, String member, String what, boolean voidResult) {

        String key() {
            return file + "#" + member;
        }

        @Override
        public String toString() {
            return file + ", in " + member + ": " + what;
        }
    }

    /** The part of a file a site's buttons are looked for in, and its name. */
    private record Scope(String name, String code) {
    }

    /**
     * The rule over a set of files (name to code, comments and literals stripped).
     *
     * @param trapped     the sites that may not close
     * @param alertSites  how many Alert sites were found
     * @param otherSites  how many other raw dialog sites were found
     */
    private record Scan(List<Site> trapped, int alertSites, int otherSites) {

        Scan {
            trapped = List.copyOf(trapped);
        }

        static Scan over(Map<String, String> files) {
            List<Site> trapped = new ArrayList<>();
            int alerts = 0;
            int others = 0;
            for (Map.Entry<String, String> file : files.entrySet()) {
                String code = file.getValue();
                Matcher built = CONSTRUCTION.matcher(code);
                while (built.find()) {
                    String type = built.group(1);
                    Scope scope = scopeOf(code, built.start());
                    boolean alert = type.equals("Alert");
                    boolean keepsDefaults = alert
                            ? keepsAlertDefaults(arguments(code, built.end() - 1), scope.code())
                            : !type.equals("Dialog") && !BUTTONS_CHANGED.matcher(scope.code()).find();
                    if (alert) {
                        alerts++;
                    } else {
                        others++;
                    }
                    if (!keepsDefaults && !CANCEL_CAPABLE.matcher(scope.code()).find()) {
                        trapped.add(new Site(file.getKey(), scope.name(), built.group().replaceAll("\\s+", " "),
                                scope.code().contains("<Void>")));
                    }
                }
                Matcher declared = SUBCLASS.matcher(code);
                while (declared.find()) {
                    String name = declared.group(1);
                    if (name.equals("DawgDialog")) {
                        continue;
                    }
                    boolean alert = declared.group(2).equals("Alert");
                    Matcher superCall = SUPER_CALL.matcher(code);
                    boolean keepsDefaults = alert && keepsAlertDefaults(
                            superCall.find() ? arguments(code, superCall.end() - 1) : List.of(), code);
                    if (alert) {
                        alerts++;
                    } else {
                        others++;
                    }
                    if (!keepsDefaults && !CANCEL_CAPABLE.matcher(code).find()) {
                        trapped.add(new Site(file.getKey(), "class " + name,
                                declared.group().replaceAll("\\s+", " "), code.contains("<Void>")));
                    }
                }
            }
            return new Scan(trapped, alerts, others);
        }

        /**
         * Whether an Alert keeps JavaFX's closing rule without a cancel name:
         * its type's defaults (not {@code NONE}, no button passed, no list
         * changed), or exactly one button passed and no list changed.
         */
        private static boolean keepsAlertDefaults(List<String> arguments, String scope) {
            if (BUTTONS_CHANGED.matcher(scope).find()) {
                return false;
            }
            int buttons = Math.max(0, arguments.size() - 2);
            boolean none = !arguments.isEmpty() && NONE.matcher(arguments.getFirst()).find();
            return buttons == 1 || (buttons == 0 && !none);
        }
    }

    /**
     * The scope of the construction at {@code position}: the body of the
     * innermost method, constructor or static initializer around it (lambda
     * and statement blocks are looked through); outside any, the field or
     * initializer of the type body around it; outside any type, the file.
     */
    private static Scope scopeOf(String code, int position) {
        int depth = 0;
        for (int i = position - 1; i >= 0; i--) {
            char c = code.charAt(i);
            if (c == '}') {
                depth++;
            } else if (c == '{' && depth > 0) {
                depth--;
            } else if (c == '{') {
                String member = memberOpenedAt(code, i);
                if (member != null) {
                    return new Scope(member, balanced(code, i));
                }
                if (opensTypeBody(code, i)) {
                    return memberOfTypeBody(code, i, position);
                }
            }
        }
        return new Scope("(file)", code);
    }

    private static final Pattern BEFORE_BODY = Pattern.compile("\\)\\s*(?:throws\\s+[\\w.,\\s]+)?$");
    private static final Pattern NAME_BEFORE_PARAMETERS = Pattern.compile("(\\w+)\\s*$");
    private static final Pattern ANONYMOUS_CLASS = Pattern.compile(
            "\\bnew\\s+(?:\\w+\\s*\\.\\s*)*\\w+\\s*" + TYPE_ARGUMENTS + "\\s*$");
    private static final Pattern TYPE_HEADER = Pattern.compile(
            "\\b(?:class|interface|enum)\\s+\\w+|\\brecord\\s+\\w+\\s*(?:<[^>]*>)?\\s*\\(");
    /** A call's receiver, a record's or an anonymous class's head: not a method or a constructor. */
    private static final Pattern NOT_A_DECLARATION = Pattern.compile("(?:\\.|\\brecord|\\bnew)\\s*$");
    private static final Set<String> STATEMENTS = Set.of("if", "for", "while", "switch", "catch", "synchronized",
            "try");

    /**
     * The name of the method or constructor whose body {@code brace} opens,
     * {@code "static initializer"} for one, or {@code null} for any other
     * block: a statement's, a lambda's, a type's.
     */
    private static String memberOpenedAt(String code, int brace) {
        if (header(code, brace).strip().equals("static")) {
            return "static initializer";
        }
        Matcher parameters = BEFORE_BODY.matcher(code).region(Math.max(0, brace - 300), brace);
        if (!parameters.find()) {
            return null;
        }
        int open = openingParenthesis(code, parameters.start());
        if (open < 0) {
            return null;
        }
        String before = code.substring(Math.max(0, open - 300), open);
        Matcher name = NAME_BEFORE_PARAMETERS.matcher(before);
        if (ANONYMOUS_CLASS.matcher(before).find() || !name.find() || STATEMENTS.contains(name.group(1))) {
            return null;
        }
        boolean declaration = !NOT_A_DECLARATION.matcher(before.substring(0, name.start(1))).find();
        return declaration ? name.group(1) : null;
    }

    private static boolean opensTypeBody(String code, int brace) {
        if (TYPE_HEADER.matcher(header(code, brace)).find()) {
            return true;
        }
        Matcher parameters = BEFORE_BODY.matcher(code).region(Math.max(0, brace - 300), brace);
        if (!parameters.find()) {
            return false;
        }
        int open = openingParenthesis(code, parameters.start());
        return open >= 0 && ANONYMOUS_CLASS.matcher(code.substring(Math.max(0, open - 300), open)).find();
    }

    /** The text since the previous {@code ;}, {@code {} or {@code }} before {@code brace}. */
    private static String header(String code, int brace) {
        int start = Math.max(code.lastIndexOf(';', brace - 1),
                Math.max(code.lastIndexOf('{', brace - 1), code.lastIndexOf('}', brace - 1))) + 1;
        return code.substring(start, brace);
    }

    /** The member — a field with its initializer, or an initializer block — of the type body at {@code open}. */
    private static Scope memberOfTypeBody(String code, int open, int position) {
        int start = open + 1;
        int depth = 0;
        for (int i = open + 1; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(' || c == '{' || c == '[') {
                depth++;
            } else if (c == ')' || c == '}' || c == ']') {
                if (depth == 0) {
                    break;
                }
                depth--;
                if (depth == 0 && c == '}') {
                    if (i >= position) {
                        return new Scope("a field or initializer", code.substring(start, i + 1));
                    }
                    start = i + 1;
                }
            } else if (c == ';' && depth == 0) {
                if (i >= position) {
                    return new Scope("a field or initializer", code.substring(start, i + 1));
                }
                start = i + 1;
            }
        }
        return new Scope("(file)", code);
    }

    /** The top-level, comma-separated arguments of the call whose {@code (} is at {@code open}. */
    private static List<String> arguments(String code, int open) {
        int close = closingParenthesis(code, open);
        String inside = code.substring(open + 1, close);
        List<String> arguments = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < inside.length(); i++) {
            char c = inside.charAt(i);
            if (c == '(' || c == '{' || c == '[') {
                depth++;
            } else if (c == ')' || c == '}' || c == ']') {
                depth--;
            } else if (c == ',' && depth == 0) {
                arguments.add(inside.substring(start, i).strip());
                start = i + 1;
            }
        }
        if (!inside.isBlank()) {
            arguments.add(inside.substring(start).strip());
        }
        return arguments;
    }

    private static int closingParenthesis(String code, int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return i;
            }
        }
        throw new AssertionError("unbalanced parentheses");
    }

    private static int openingParenthesis(String code, int close) {
        int depth = 0;
        for (int i = close; i >= 0; i--) {
            char c = code.charAt(i);
            if (c == ')') {
                depth++;
            } else if (c == '(' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static String balanced(String code, int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return code.substring(open, i + 1);
            }
        }
        throw new AssertionError("unbalanced braces");
    }
}
