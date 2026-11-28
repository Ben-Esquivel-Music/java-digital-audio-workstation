package com.benesquivelmusic.daw.app.diagnostics;

import java.util.Objects;
import java.util.Optional;

/**
 * A subject the failing site declares to the funnel (story 336): the plugin
 * a dispose worker is disposing now (story 336, studio-engineer ruling E10),
 * and the command the command palette runs. The
 * funnel never infers what failed from frames, focus or the last event; only
 * a site that knows says so, and the toast then names it.
 *
 * <p>The site catches and reports, rather than setting a per-thread subject
 * the default handler reads: a scoped binding is gone by the time the
 * exception reaches the top of the thread, and a thread-local never removed
 * would leak onto the FX thread where a test's plugin-menu worker is
 * {@code Runnable::run}.</p>
 *
 * @param category the failure's category slug, for example {@link #PLUGIN_DISPOSE}
 * @param subject  what the site was working on, as the user knows it
 */
public record DeclaredSubject(String category, String subject) {

    /** A plugin's {@code dispose()} failed (story 336, studio-engineer ruling E10). */
    public static final String PLUGIN_DISPOSE = "plugin.dispose";

    public DeclaredSubject {
        Objects.requireNonNull(category, "category must not be null");
        Objects.requireNonNull(subject, "subject must not be null");
    }

    /**
     * The subject of a plugin's disposal.
     *
     * @param pluginName the plugin's display name, as its insert slot shows it
     * @return the {@link #PLUGIN_DISPOSE} subject naming it
     */
    public static DeclaredSubject pluginDisposal(String pluginName) {
        return new DeclaredSubject(PLUGIN_DISPOSE, pluginName);
    }

    /**
     * The subject of a command run from the command palette.
     *
     * @param commandLabel the command's label, as the palette lists it
     * @return the {@link FailureFunnel#UI_HANDLER} subject naming it
     */
    public static DeclaredSubject paletteCommand(String commandLabel) {
        return new DeclaredSubject(FailureFunnel.UI_HANDLER, commandLabel);
    }

    /**
     * Runs {@code work}; a throwable it throws reaches the installed funnel
     * ({@link FailureFunnel#installed()}) exactly once, as that very
     * throwable, under this subject (the story-334 note). With no funnel
     * installed it is rethrown unchanged, as it would be without this method.
     *
     * @param work the work to run
     * @return {@code true} when {@code work} completed, {@code false} when it
     *         threw and the funnel took the failure
     */
    public boolean runGuarded(Runnable work) {
        Objects.requireNonNull(work, "work must not be null");
        try {
            work.run();
            return true;
        } catch (Throwable failure) {
            Optional<FailureFunnel> funnel = FailureFunnel.installed();
            if (funnel.isEmpty()) {
                GuardedThrowables.<RuntimeException>rethrow(failure);
                return false;
            }
            funnel.get().reportDeclared(this, failure);
            return false;
        }
    }

    /**
     * Wraps {@code work} so that it runs as {@link #runGuarded(Runnable)} runs it.
     *
     * @param work the work to run
     * @return the guarded work
     */
    public Runnable guard(Runnable work) {
        Objects.requireNonNull(work, "work must not be null");
        return () -> runGuarded(work);
    }
}
