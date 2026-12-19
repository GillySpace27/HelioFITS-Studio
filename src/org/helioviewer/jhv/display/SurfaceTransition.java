package org.helioviewer.jhv.display;

import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.thread.EDTTimer;

/**
 * Morphs the coronagraph surface between plane of sky and the Thomson sphere instead of switching.
 *
 * <p>This is a geometry morph, not a crossfade, which is why it is separate from
 * {@link ProjectionTransition}: nothing is drawn twice and nothing is blended. The surface model
 * was already a float uniform the vertex stage compared against 1, so making it a continuous
 * blend in [0, 1] turns the same expression into a morph: {@code depth = blend * r^2 / D} carries
 * every vertex from flat to curved along its own line of sight.
 *
 * <p>That the geometry falls out of one number is worth stating, because it is what makes the
 * animation honest rather than decorative. Every intermediate frame is a real surface, the one
 * where the brightness is placed a fraction of the way toward the Thomson depth, and the imagery
 * is sampled against it. It is not two pictures dissolved into each other.
 *
 * <p>The crop radius is carried along with it, from the full field at 0 to the observer distance
 * at 1. Snapping that at either end would put a hard pop into an otherwise smooth movement, since
 * the Thomson model has no surface past r = D and the outer field has to go.
 */
public final class SurfaceTransition {

    // Long enough to read as a movement rather than a jump, short enough not to be in the way of
    // someone comparing the two surfaces by switching back and forth.
    private static final int DURATION_MS = 420;

    private static final class State {
        boolean animateEnabled = !"false".equals(Settings.getProperty("display.animateSurfaceChanges"));
        double from;
        double to;
        long startNanos;
        long lastRenderNanos;
        boolean active;
    }

    /** Where the morph is now, as the family parameter: 0 plane of sky, 1 Thomson, 1/2 celestial. */
    private static double blend = Display.getSurfaceModel().depthFactor();
    private static final State state = new State();
    private static final EDTTimer driver = new EDTTimer(8, SurfaceTransition::step);

    public static boolean isAnimateEnabled() {
        return state.animateEnabled;
    }

    public static void setAnimateEnabled(boolean enabled) {
        if (state.animateEnabled == enabled)
            return;
        state.animateEnabled = enabled;
        Settings.setProperty("display.animateSurfaceChanges", Boolean.toString(enabled));
    }

    /** The blend the renderer should draw with. */
    public static double blend() {
        if (state.active) {
            long now = System.nanoTime();
            state.lastRenderNanos = now;
            advanceTo(now);
        }
        return blend;
    }

    public static boolean isActive() {
        return state.active;
    }

    /**
     * Begin moving toward a model. Called from {@link Display#setSurfaceModel}, so every route to
     * the setting animates: the palette, a restored session, and the exclusivity rule that drops
     * back to plane of sky when the viewpoint moves inside the field.
     */
    public static void requestSurface(SurfaceModel target) {
        double want = target.depthFactor();
        if (!state.animateEnabled) {
            blend = want;
            state.active = false;
            driver.stop();
            DisplayController.display();
            return;
        }
        if (want == state.to && state.active)
            return; // already on the way there
        if (want == blend) {
            state.active = false;
            driver.stop();
            return;
        }
        state.from = blend;
        state.to = want;
        state.startNanos = System.nanoTime();
        state.lastRenderNanos = state.startNanos;
        state.active = true;
        driver.start();
    }

    private static void advanceTo(long now) {
        double t = Math.clamp(((now - state.startNanos) * 1e-6) / DURATION_MS, 0, 1);
        // Smoothstep: the surface leaves and arrives at rest, so the eye reads one movement rather
        // than a start and a stop.
        blend = state.from + (state.to - state.from) * (t * t * (3 - 2 * t));
        if (t >= 1) {
            blend = state.to;
            state.active = false;
            driver.stop();
        }
    }

    private static void step() {
        if (!state.active) {
            driver.stop();
            return;
        }
        long now = System.nanoTime();
        advanceTo(now);
        if (state.active && org.helioviewer.jhv.movie.Player.isPlaying() && (now - state.lastRenderNanos) < 10_000_000L)
            return;
        DisplayController.display();
    }

    private SurfaceTransition() {}
}
