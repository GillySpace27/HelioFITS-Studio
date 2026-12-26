package org.helioviewer.jhv.display;

import java.util.function.DoubleUnaryOperator;

import org.helioviewer.jhv.app.state.ViewState;
import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.layers.ImageLayers;
import org.helioviewer.jhv.math.PolarBasis;
import org.helioviewer.jhv.math.Vec2;
import org.helioviewer.jhv.math.Vec3;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.time.JHVTime;

/**
 * CMETracker's Pin: the view moves with the target, so the target stays where it was framed while
 * the zoom, the warp and the crop stay the user's.
 *
 * <p>The translation is worked out for each view as it is about to be drawn (GLRenderer.displayScene
 * and GLGrab, through CMETracker.pin), not when the movie's clock moves. Frames are decoded in the
 * background, so a new time is announced before its picture is there; a view moved on the
 * announcement slides away under the old picture and jumps back when the new one lands. For the
 * same reason nothing is eased: the picture steps from frame to frame, and the view must step with it.
 *
 * <p>What is held is a place on the screen, as a fraction of the view's height from its centre.
 * Zooming therefore happens about the target, and a pan moves the place it is held at.
 */
final class PinnedView {

    private static final class State {
        boolean held;       // the current track has placed its target
        boolean centre;     // place it at the centre, whatever is on screen
        double x, y;        // where it is held
        double pageX, pageY; // the target's position on the page at the last draw
        double tx, ty;      // the translation last written; any other value there is the user's
        double beforeX, beforeY; // the translation before the track, for cancel
        MapMode mode;       // the layout tx, ty and before belong to; null before the first pin
        boolean in3D;
    }

    private static final State state = new State();

    /** The maps a pan can hold a point on. Latitudinal has no corona, Observer Sky is aimed, not panned. */
    static boolean supports(MapMode mode) {
        return mode != MapMode.Latitudinal && mode != MapMode.ObserverSky;
    }

    // One solar radius is the same length everywhere on the page, so the target keeps its shape and
    // size as it moves.
    private static boolean isLinear(MapMode mode) {
        return mode == MapMode.Orthographic || mode == MapMode.HPC
                || (mode == MapMode.Helioradial && ViewState.getWarpLambda() == 1);
    }

    /**
     * Get ready to pin a target that enters at {@code start}. A framed target is left alone: the
     * frame and the projection change only when the target is not in the field now, or when the
     * projection is not linear. After either change it is held at the centre.
     */
    static void enter(DoubleUnaryOperator radius, long start) {
        long now = Player.getTime().milli;
        double field = ImageLayers.getLargestRadialSize();
        boolean inField = now >= start && (field <= 1 || radius.applyAsDouble(now) <= field);
        if (!inField)
            Player.setTime(new JHVTime(start));
        boolean linear = isLinear(ViewState.getProjection());
        if (!linear)
            ViewState.setProjection(MapMode.Orthographic);
        state.centre = !inField || !linear;
    }

    /** A new track: its target is placed at the next draw. */
    static void begin() {
        state.held = false;
    }

    /**
     * Move the view so that the plane-of-sky point ({@code radius} in solar radii, {@code paDeg}
     * counter-clockwise from solar north, as {@code observer} sees it) stays where it is held.
     */
    static void hold(MapView view, Viewport vp, Position observer, double radius, double paDeg) {
        if (!supports(view.mode()))
            return;
        Vec2 page = page(view, vp, observer, radius, paDeg);
        double width = view.cameraWidth(vp);
        if (!Double.isFinite(page.x) || !Double.isFinite(page.y) || !(width > 0))
            return;

        Camera camera = view.camera;
        double tx = camera.getTranslationX(), ty = camera.getTranslationY();
        boolean sameLayout = view.mode() == state.mode && view.rendersIn3D() == state.in3D;
        boolean moved = tx != state.tx || ty != state.ty;
        if (!sameLayout || (!state.held && moved)) { // a projection switch resets the camera: what cancel goes back to is this
            state.beforeX = tx;
            state.beforeY = ty;
        }
        if (!state.held) {
            state.x = (page.x + tx) / width;
            state.y = (page.y + ty) / width;
            if (state.centre || Math.abs(state.x) > 0.5 * vp.aspect || Math.abs(state.y) > 0.5)
                state.x = state.y = 0;
            state.held = true;
            state.centre = false;
        } else if (sameLayout && moved) { // panned, or Reset View: against the last page, so that no motion of the target leaks in
            state.x = (state.pageX + tx) / width;
            state.y = (state.pageY + ty) / width;
        }
        state.pageX = page.x;
        state.pageY = page.y;
        state.mode = view.mode();
        state.in3D = view.rendersIn3D();
        state.tx = state.x * width - page.x;
        state.ty = state.y * width - page.y;
        camera.setTranslation(state.tx, state.ty);
    }

    /** Hand the view back as it was before the pin, unless it has been moved or switched since. */
    static void restore() {
        Camera camera = Display.getCamera();
        if (Display.mode == state.mode && Display.mode.rendersIn3D() == state.in3D
                && camera.getTranslationX() == state.tx && camera.getTranslationY() == state.ty)
            camera.setTranslation(state.beforeX, state.beforeY);
        state.mode = null;
    }

    // Where the point is drawn, in the units the camera translation is in. The corona is taken to
    // be on the plane of sky, as the tracker's radius is.
    private static Vec2 page(MapView view, Viewport vp, Position observer, double radius, double paDeg) {
        Vec3 sky = PolarBasis.vec3(radius, Math.toRadians(paDeg));
        if (!view.rendersIn3D())
            return view.projectToScreen(vp, observer.toQuat().rotateInverseVector(sky));

        Position placedBy = observer;
        if (view.isHelioradial()) { // the 3D warped surface, which can be placed facing the viewpoint instead
            placedBy = Display.surfaceObserver(view.viewpoint(), observer);
            MapScale scale = view.scale(vp);
            sky = WarpGeometry.warpWorld(scale, sky, scale.warpOuterRadius());
        }
        Vec3 at = view.viewRotation().rotateVector(placedBy.toQuat().rotateInverseVector(sky));
        return new Vec2(at.x, at.y);
    }

    private PinnedView() {}

}
