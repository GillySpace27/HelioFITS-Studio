package org.helioviewer.jhv.display;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleUnaryOperator;

import javax.annotation.Nullable;

import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.astronomy.Sun;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.ImageLayers;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.thread.EDTTimer;
import org.helioviewer.jhv.time.TimeListener;
import org.helioviewer.jhv.view.View;

// Pins a radially moving feature at a fixed fraction of the radial field of view by animating
// the warp lambda with movie time: as the front travels outward the Box-Cox warp is
// re-solved every frame so the front stays at a constant screen radius while the corona
// rubber-bands around it. Works in either projection that uses lambda — Helioradial (disk)
// and HelioradialUnrolled (unwrap) share the warp, so the same solve drives both; CROP mode
// additionally works in Orthographic, where the crop sizes the camera. Transient, like
// camera tracking: engaged from a CACTus event dialog, disengaged by moving the driving
// slider or leaving the projections the current mode can act on.
//
// The feature is whatever supplies a plane-of-sky radius and position angle for a movie time: a
// CACTus front, extrapolated at constant speed, or a comet's sampled ephemeris. Everything below
// this line only ever asks those two questions, which is why one solve serves both.
public final class CMETracker implements TimeListener.Change {

    private static final double SCREEN_FRACTION = 0.60; // front pinned at this fraction of the outer FOV radius
    private static final double EDGE_FRACTION = 0.10;   // log-radial band held at the FOV edges: below it the entry
                                                        // lambda is held (the front emerges naturally), beyond it
                                                        // the lambda freezes and the front drifts out
    static final double ONSET_RSUN = 2.4;               // front start radius; matches SWEKLayer.DIST_SUN_BEGIN so
                                                        // the drawn CACTus arc rides exactly at the pinned front

    // Which knob is animated to hold the front. WARP re-solves the Box-Cox lambda against a fixed
    // outer radius (the corona rubber-bands around a stationary front); CROP holds lambda and
    // re-solves the outer radius instead, so the field of view widens as the CME travels — the
    // linear counterpart, closer to a zoom-out that follows the front. PIN animates neither: the
    // view is translated with the target, in radius and in angle, at whatever zoom, warp and crop
    // the user has (PinnedView).
    public enum Mode {
        WARP("Warp (λ)"), CROP("Crop"), PIN("Pin");

        private final String label;

        Mode(String _label) {
            label = _label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private static Mode mode = Mode.WARP;

    public static Mode getMode() {
        return mode;
    }

    public static void setMode(Mode _mode) {
        mode = _mode;
        if (tracking) {
            PinnedView.begin();
            solveAndSet(animMilli); // re-pin with the other knob straight away
        }
    }

    private static final CMETracker instance = new CMETracker();
    private static final List<Runnable> listeners = new ArrayList<>(); // notified when tracking engages/disengages

    // Radius in solar radii and position angle in degrees, both as functions of movie time in
    // milliseconds. The radius drives the solve; the angle only places the marker.
    private static DoubleUnaryOperator radiusOf = milli -> ONSET_RSUN;
    private static DoubleUnaryOperator angleOf = milli -> 0;

    // Movie frames arrive at the ~20 fps playback timer (one cached frame per tick), so solving
    // lambda straight off the frame time makes the warp step. Instead we ease a continuous
    // "animation time" toward the latest frame time on a 60 fps timer and solve lambda for the
    // interpolated front — the front stays exactly pinned (lambda is solved for the same radius
    // the marker uses) while the corona glides between frames.
    private static boolean tracking;
    private static double targetMilli; // latest frame's movie time
    private static double animMilli;   // eased movie time actually driving the warp + marker
    // After this movie time the solve holds the view it had then, so the front runs on across a
    // still field and off the edge; the marker keeps following the front. Infinite: no hold.
    private double holdMilli = Double.POSITIVE_INFINITY; // on the singleton: per-track state, not a new mutable static
    private CmeFronts.Guess guess; // the onset and speed being followed, or that a measurement of this front started from; null for a comet
    private static final EDTTimer smoother = new EDTTimer(16, CMETracker::step);

    // The knobs as they were before tracking took them, for cancel(). Retaken on engage unless the
    // knobs still hold what tracking last wrote: the panels stop and re-engage to switch CME or
    // mode, and that must keep the user's values, not the previous track's last solve.
    private static final class Knobs {
        double lambda = Double.NaN, outer = Double.NaN;
    }
    private static final Knobs before = new Knobs();
    private static final Knobs left = new Knobs(); // what tracking last wrote; NaN when it has not

    /** A CACTus front: constant speed out from ONSET_RSUN at the catalogued onset, on a fixed angle. */
    public static void track(double speedKmSec, long onsetMilli, double positionAngleDeg) {
        track(constantSpeed(speedKmSec, onsetMilli), milli -> positionAngleDeg);
        instance.guess = new CmeFronts.Guess(onsetMilli, speedKmSec);
    }

    /** The onset and speed the tracked CME was given by, or null when nothing, or a comet, is tracked. */
    @Nullable
    public static CmeFronts.Guess guess() {
        return tracking ? instance.guess : null;
    }

    /** Goes on tracking the same front by a better, or the first, knowledge of its height: the angle, the hold and the guess stay. */
    public static void follow(DoubleUnaryOperator radius) {
        if (!tracking)
            return;
        radiusOf = radius;
        solveAndSet(animMilli);
        DisplayController.display();
    }

    /** The height such a front has: solar radii for a time in milliseconds. */
    public static DoubleUnaryOperator constantSpeed(double speedKmSec, long onsetMilli) {
        return milli -> ONSET_RSUN + speedKmSec * (milli - onsetMilli) / Sun.RadiusMeter; // km/s * milli == m
    }

    public static void track(DoubleUnaryOperator radius, DoubleUnaryOperator positionAngle) {
        radiusOf = radius;
        instance.guess = null;
        instance.holdMilli = Double.POSITIVE_INFINITY; // a new track starts unheld; cmeTrack's hold_after sets it after
        angleOf = positionAngle;
        // Each knob on its own: a WARP track leaves lambda as it solved it, so a crop the user moved
        // since must not retake lambda from that solve.
        if (Display.getWarpLambda() != left.lambda)
            before.lambda = Display.getWarpLambda();
        if (Display.getWarpOuterRadius() != left.outer)
            before.outer = Display.getWarpOuterRadius();
        PinnedView.begin();
        tracking = true;
        targetMilli = animMilli = Player.getTime().milli; // snap on engage, no ease-in from a stale value
        Player.addTimeListener(instance); // no-op when already registered
        solveAndSet(animMilli);
        smoother.start();
        fireChanged();
        DisplayController.display();
    }

    /**
     * The frame and the projection a track starts from, before track(): Warp and Crop jump to
     * {@code start} and work in Helioradial, Pin keeps what the user framed when it can.
     */
    public static void enter(DoubleUnaryOperator radius, long start) {
        if (mode == Mode.PIN) {
            PinnedView.enter(radius, start);
            return;
        }
        Player.setTime(new org.helioviewer.jhv.time.JHVTime(start));
        org.helioviewer.jhv.app.state.ViewState.setProjection(MapMode.Helioradial); // no-op if already there; fits on entry
    }

    /**
     * Pin: move this view, about to be drawn, with the target. The target is taken where the
     * picture on screen shows it, at the time and from the observer of the active layer's frame,
     * which may still be the frame before the one the clock is on.
     */
    public static void pin(MapView view) {
        if (!tracking || mode != Mode.PIN)
            return;
        ImageLayer layer = Layers.getActiveImageLayer();
        int idx = layer == null ? -1 : layer.isVisibleIdx();
        View.ImageData shown = idx < 0 ? null : layer.getImageData();
        Position observer = shown == null ? view.viewpoint() : shown.metaData().getViewpoint();
        targetMilli = animMilli = observer.time.milli; // the marker goes with the picture too
        PinnedView.hold(view, Display.getViewports()[Math.clamp(idx, 0, Display.getViewports().length - 1)], observer,
                Math.max(solveRadius(animMilli), 0), angleOf.applyAsDouble(Math.min(animMilli, instance.holdMilli)));
    }

    public static void stop() {
        if (!tracking)
            return;
        tracking = false; // the listener stays registered: removal inside Player's forEach would throw
        smoother.stop();
        fireChanged();
    }

    /** Finish the ease now: a still or an exported frame must not catch the crop mid-way. */
    public static void settle() {
        if (!tracking)
            return;
        animMilli = targetMilli;
        solveAndSet(animMilli);
        smoother.stop();
    }

    public static boolean isSettled() {
        return !tracking || animMilli == targetMilli;
    }

    /** Stop, and hand the warp and crop back as they were before tracking engaged. */
    public static void cancel() {
        if (!tracking)
            return;
        stop();
        // Pin drives neither knob, so it takes back only what an earlier Warp or Crop track left there.
        if (mode != Mode.PIN || Display.getWarpLambda() == left.lambda)
            Display.setWarpLambda(before.lambda);
        if (mode != Mode.PIN || Display.getWarpOuterRadius() == left.outer)
            Display.setWarpOuterRadius(before.outer);
        PinnedView.restore();
        fireSolved(); // the sliders follow, as they do a solve
        left.lambda = left.outer = Double.NaN; // after: these are the user's values again, not tracking's
        DisplayController.display();
    }

    public static boolean isTracking() {
        return tracking;
    }

    // The eased front radius (R_sun) currently driving the warp — a constant-speed extrapolation
    // from the catalog onset at the interpolated animation time. The front marker uses this so it
    // stays on the freeze circle even mid-ease (lambda is solved for the same radius).
    public static double currentFront() {
        return radiusOf.applyAsDouble(animMilli);
    }

    public static double positionAngleDeg() {
        return angleOf.applyAsDouble(animMilli);
    }

    public static double screenFraction() {
        return SCREEN_FRACTION;
    }

    // Where the on-screen marker sits: the eased front, but never inside the limb. Hours before
    // onset the extrapolated radius goes negative, which draws on the opposite position angle, so
    // the marker swept in across the Sun; instead it waits on the limb and rises with the CME.
    public static double markerRadius() {
        return Math.max(currentFront(), 1);
    }

    /** The movie time to place other markers at: the eased one while tracking, so they glide with this one. */
    public static long markerTime(long shown) {
        return tracking ? Math.round(animMilli) : shown;
    }

    // Notified (on the EDT) whenever tracking turns on or off — the SWEK "Track"/"Tracking"
    // button uses this to reflect the state. Listeners live for the app; register once.
    public static void addChangeListener(Runnable r) {
        listeners.add(r);
    }

    public static void removeChangeListener(Runnable r) {
        listeners.remove(r);
    }

    private static void fireChanged() {
        for (Runnable r : listeners)
            r.run();
    }

    // Notified after every solve, so the toolbar sliders can follow the knob tracking is driving
    // (the solve writes straight to Display, bypassing the widgets).
    private static final List<Runnable> solveListeners = new ArrayList<>();

    public static void addSolveListener(Runnable r) {
        solveListeners.add(r);
    }

    private static void fireSolved() {
        left.lambda = Display.getWarpLambda();
        left.outer = Display.getWarpOuterRadius();
        for (Runnable r : solveListeners)
            r.run();
    }

    @Override
    public void timeChanged(long milli) {
        if (!tracking)
            return;
        // Disengage only when the current projection cannot show what tracking is doing: the
        // lambda solve needs a warp mode, while the crop also reaches Orthographic
        // through the camera, so crop-mode tracking survives the switch to the plain sky view.
        // Judged by the projection asked for, not Display.mode: an interactive switch crossfades and
        // lands a GL frame later, so a Track that switches to Helioradial was let go by the very next
        // frame while the screen still showed Orthographic (2026-12-04).
        MapMode shown = org.helioviewer.jhv.app.state.ViewState.getProjection();
        boolean effective = switch (mode) {
            case WARP -> shown.usesWarpLambda();
            case CROP -> shown.usesWarpCrop();
            case PIN -> PinnedView.supports(shown);
        };
        if (!effective) {
            tracking = false;
            smoother.stop();
            fireChanged();
            return;
        }
        if (mode == Mode.PIN) { // nothing to ease: pin() moves the view as each frame is drawn
            targetMilli = animMilli = milli;
            return;
        }
        // The ease exists to smooth forward frame-to-frame motion. A backward jump — the movie
        // looping, or a backward scrub — must NOT be eased: easing would walk the solve back
        // through the whole pass, undoing the zoom gradually and then jumping again once the front
        // re-appears. Snap instead, so each pass starts at the right place and only ever widens.
        if (milli < animMilli) {
            animMilli = milli;
            solveAndSet(animMilli);
            DisplayController.display();
        }
        targetMilli = milli;
        if (!smoother.isRunning())
            smoother.start(); // resume easing toward the new frame
    }

    // 60 fps: ease the animation time toward the latest frame, then re-solve lambda and render.
    private static void step() {
        if (!tracking) {
            smoother.stop();
            return;
        }
        animMilli += (targetMilli - animMilli) * 0.3;
        boolean converged = Math.abs(targetMilli - animMilli) < 1;
        if (converged)
            animMilli = targetMilli;
        solveAndSet(animMilli);
        DisplayController.display();
        if (converged)
            smoother.stop(); // caught up; the next frame's timeChanged restarts it
    }

    /** Hold the view from movie time {@code milli} on (see holdMilli); infinite clears it. */
    public static void setHold(double milli) {
        instance.holdMilli = milli;
        if (tracking)
            solveAndSet(animMilli);
    }

    // The front radius the solve pins: the real one until the hold, then the one at the hold.
    static double solveRadius(double milli) {
        return radiusOf.applyAsDouble(Math.min(milli, instance.holdMilli));
    }

    private static void solveAndSet(double milli) {
        if (mode == Mode.PIN) // pin() does it, as the frame is drawn
            return;
        double rCme = solveRadius(milli);
        if (mode == Mode.CROP) {
            solveCrop(rCme);
            fireSolved();
            return;
        }
        double userOut = Display.getWarpOuterRadius(); // honor the radial crop, like the renderer
        double rOut = userOut > 0 ? userOut : ImageLayers.getLargestRadialSize();
        if (rOut <= 1) // no warped corona visible: hold lambda
            return;
        double logOut = Math.log(rOut);
        double rEnter = Math.exp(EDGE_FRACTION * logOut);
        double rExit = Math.exp((1 - EDGE_FRACTION) * logOut);
        Display.setWarpLambda(solve(Math.clamp(rCme, rEnter, rExit), rOut));
        fireSolved();
    }

    // CROP mode: lambda is the user's, so widen/narrow the radial crop until the front sits at
    // SCREEN_FRACTION. Set through Display (not the toolbar slider) so this does not trip the
    // slider's disengage listener, exactly as the lambda path does.
    private static void solveCrop(double rCme) {
        double maxOut = ImageLayers.getLargestRadialSize(); // never crop wider than the data
        if (maxOut <= 1)
            return;
        // Before onset, park at the front's start radius rather than skipping the solve. Skipping
        // left the crop holding the previous pass's fully-widened value, which then snapped inward
        // the moment the front appeared. Clamping keeps a CME's pass monotone: tightest at onset,
        // widening from there. A comet, which comes in before it goes out, is clamped by the same
        // floor for a different reason: nothing is worth cropping tighter than the occulter.
        double r = Math.max(rCme, ONSET_RSUN);
        // A non-warp view (Orthographic) displays radius linearly whatever lambda says, and the
        // Box-Cox map at lambda = 1 IS the linear map, so solving with 1 pins the front exactly
        // there; warp modes keep the user's lambda.
        double lambda = Display.mode.usesWarpLambda() ? Display.getWarpLambda() : 1;
        Display.setWarpOuterRadius(solveOuter(r, lambda, maxOut));
    }

    /**
     * Normalized radial screen position of physical radius r with the view cut at rOut, for a
     * given lambda, asked of the renderer's own scale with lambda as a free variable so it can be
     * solved for. Orthographic has no warp, and its crop sizes a linear camera, so there it is
     * simply r / rOut.
     *
     * <p>This used to be a hand copy of BoxCoxRadialScale.toUnitY, and the copy was wrong twice
     * over. It anchored the limb at max(1/R, 1/(1 + boxcox)) and stopped there, while the real
     * scale multiplies that anchor by the disk scale (0.5 as shipped) and clamps it, so every
     * solve was against a map nobody was drawing: by 0.08 in normalized radius near the occulter
     * and 0.006 out at 25 solar radii. A CME front cannot falsify that, having no true position to
     * be wrong about; a comet can, and did. And it modelled the old Crop, which renormalized the
     * warp to the crop, where the Crop now only cuts a warp normalized over the full field.
     */
    private static double unitY(double r, double rOut, double lambda) {
        if (!Display.mode.usesWarpLambda())
            return r / rOut;
        return MapScale.boxCoxRadialCrop(Display.fullWarpFieldRadius(), rOut, lambda).toUnitY(r);
    }

    // Find lambda in [-1, 1] such that the front lands at SCREEN_FRACTION of the outer FOV
    // radius: unitY(r, rOut, lambda) == SCREEN_FRACTION. The fraction decreases monotonically
    // in lambda (lambda -> -1 stretches the inner corona, pushing mid-radii outward), so bisect;
    // endpoint saturation keeps lambda continuous when the target is out of range.
    static double solve(double r, double rOut) {
        double lo = -1, hi = 1;
        for (int i = 0; i < 60; i++) {
            double mid = 0.5 * (lo + hi);
            if (unitY(r, rOut, mid) > SCREEN_FRACTION)
                lo = mid; // front lands too far out: raise lambda toward linear
            else
                hi = mid;
        }
        return 0.5 * (lo + hi);
    }

    // Find the outer radius (the Crop) that lands the front at SCREEN_FRACTION for a FIXED
    // lambda: unitY(r, rOut, lambda) == SCREEN_FRACTION. unitY falls monotonically as rOut grows —
    // a wider field of view pushes a fixed physical radius inward — in both the limb anchor and the
    // Box-Cox term, and for either sign of lambda, so bisection is safe. Bracketed below by the
    // front itself (where unitY == 1, too far out) and above by the loaded FOV; if even the full
    // FOV cannot pull the front in to SCREEN_FRACTION we saturate there and let it drift out,
    // matching how the lambda solve saturates at its endpoints.
    static double solveOuter(double r, double lambda, double maxOut) {
        double lo = Math.max(1.0001 * r, 1.1);
        if (lo >= maxOut)
            return maxOut;
        double hi = maxOut;
        if (unitY(r, hi, lambda) > SCREEN_FRACTION)
            return hi;
        for (int i = 0; i < 60; i++) {
            double mid = 0.5 * (lo + hi);
            if (unitY(r, mid, lambda) > SCREEN_FRACTION)
                lo = mid; // front still too far out: widen the FOV
            else
                hi = mid;
        }
        return 0.5 * (lo + hi);
    }

    private CMETracker() {
    }

}
