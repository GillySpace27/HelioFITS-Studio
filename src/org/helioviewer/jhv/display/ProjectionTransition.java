package org.helioviewer.jhv.display;

import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.thread.EDTTimer;

/**
 * Drives the crossfade when the projection changes: a snapshot of the outgoing scene fades
 * from opaque to transparent over the new one. Pure timing and state -- the actual GL capture
 * and blit live in GLRenderer, which is the only place a GL call is proven safe to make (every
 * GL call this app makes already runs from inside GLRenderer.display(), never from a button's
 * action listener directly, and the rendering canvas keeps its context current on the EDT with
 * no per-call make-current/release bracketing to piggyback on).
 *
 * <p>That constraint is why the switch is a two-step request/apply rather than immediate:
 * {@link #requestSwitch} (called from ViewState, on the EDT, before anything about the scene
 * changes) only records what to switch to and asks for a repaint; {@link #applyPendingSwitch}
 * (called from GLRenderer.display(), at the top, before that frame's own mapView is rebuilt)
 * captures the still-current outgoing scene, then flips Display.mode, then starts the fade.
 * The one-frame delay between a menu click and the GL-side switch is invisible: UI feedback
 * (the radio button, slider enablement) reads ViewState.getProjection(), already updated
 * synchronously in requestSwitch's caller.
 *
 * <p>A pure crossfade -- unlike a geometric morph between projections, deliberately not built
 * -- contains no motion: nothing moves or distorts, only alpha changes. That is the one
 * animation style generally considered safe for vestibular motion sensitivity, which is why it
 * defaults on; {@link #setAnimateEnabled} is the escape hatch for anyone it still bothers.
 */
public final class ProjectionTransition {

    private static final int DURATION_MS = 280;

    private static final class State {
        boolean animateEnabled = !"false".equals(Settings.getProperty("display.animateProjectionChanges"));
        // What to do once the outgoing scene has been captured. A Runnable rather than a MapMode,
        // because the fade is worth having for any change that replaces the whole picture at once, and
        // switching the observer-sky projection is one: nothing moves, every pixel is somewhere else.
        Runnable pendingSwitch;
        boolean active;
        boolean applying;
        long startNanos;
        long lastRenderNanos;
    }

    private static final State state = new State();
    // 8 ms (~120 Hz) for smooth crossfades on high-refresh displays when paused; while playback
    // is running at high FPS, step() yields to the player's own render cadence so the two timers
    // do not inject out-of-phase duplicate frames.
    private static final EDTTimer driver = new EDTTimer(8, ProjectionTransition::step);

    public static boolean isAnimateEnabled() {
        return state.animateEnabled;
    }

    public static void setAnimateEnabled(boolean enabled) {
        if (state.animateEnabled == enabled)
            return;
        state.animateEnabled = enabled;
        Settings.setProperty("display.animateProjectionChanges", Boolean.toString(enabled));
    }

    /** Called from ViewState.setProjection for an interactive switch (never for session restore,
     *  which applies instantly and deterministically like every other restored setting). */
    public static void requestSwitch(MapMode newMode, boolean preserveDiskSize) {
        requestChange(() -> Display.setMapMode(newMode, preserveDiskSize));
    }

    /**
     * Fade across an arbitrary view change, on the same two-step contract as a projection switch.
     *
     * <p>The change itself is deferred to {@link #applyPendingSwitch} rather than run here, which
     * is the whole point: the outgoing scene has to be captured while it is still the current one,
     * and the only place a GL call is proven safe is inside GLRenderer.display().
     */
    public static void requestChange(Runnable apply) {
        if (!state.animateEnabled) {
            apply.run();
            return;
        }
        state.pendingSwitch = apply;
        DisplayController.display();
    }

    public static boolean hasPendingSwitch() {
        return state.pendingSwitch != null;
    }

    /**
     * Capture the outgoing scene (via the given callback, which does the actual GL work while
     * the old Display.mode and mapView are still live), then flip the projection and start the
     * fade. Called once, from the top of GLRenderer.display(), before that frame rebuilds its
     * own mapView -- capturing any later would already be looking at the new projection.
     */
    public static void applyPendingSwitch(Runnable captureOutgoingScene) {
        Runnable apply = state.pendingSwitch;
        state.pendingSwitch = null;
        if (apply == null)
            return;

        captureOutgoingScene.run();
        state.applying = true;
        try {
            apply.run();
        } finally {
            state.applying = false;
        }
        state.active = true;
        state.startNanos = System.nanoTime();
        state.lastRenderNanos = state.startNanos;
        driver.start();
    }

    public static boolean isApplying() {
        return state.applying;
    }

    public static boolean isActive() {
        return state.active;
    }

    public static double fadeAlpha() {
        long now = System.nanoTime();
        state.lastRenderNanos = now;
        double elapsedMs = (now - state.startNanos) * 1e-6;
        if (elapsedMs >= DURATION_MS) {
            state.active = false;
            driver.stop();
        }
        return easedFade(elapsedMs, DURATION_MS);
    }

    // Eased 1 -> 0 over the duration (smoothstep, so the fade has no velocity kink at either
    // end) rather than the raw linear ramp. A pure function of its arguments so the curve
    // itself -- easy to get backwards with a stray sign or clamp -- can be checked without the
    // rest of the app (ProjectionTransitionCheck), unlike fadeAlpha() itself, which reads live
    // timer state.
    static double easedFade(double elapsedMs, double durationMs) {
        double t = Math.clamp(elapsedMs / durationMs, 0, 1);
        double eased = t * t * (3 - 2 * t);
        return 1 - eased;
    }

    private static void step() {
        if (!state.active) {
            driver.stop();
            return;
        }
        long now = System.nanoTime();
        if ((now - state.startNanos) * 1e-6 >= DURATION_MS) {
            state.active = false;
            driver.stop();
            DisplayController.display();
            return;
        }
        if (org.helioviewer.jhv.movie.Player.isPlaying() && (now - state.lastRenderNanos) < 10_000_000L)
            return;
        DisplayController.display();
    }

    private ProjectionTransition() {}
}
