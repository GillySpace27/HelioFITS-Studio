package org.helioviewer.jhv.display;

import java.util.List;

import javax.swing.SwingUtilities;

import org.helioviewer.jhv.app.AppInit;
import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.app.state.ViewState;
import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.math.PolarBasis;
import org.helioviewer.jhv.math.Quat;
import org.helioviewer.jhv.math.Vec2;
import org.helioviewer.jhv.math.Vec3;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.time.JHVTime;

/**
 * Track (Pin): the target stays on the same screen pixel while it moves in radius and in angle, in
 * every projection a pan can act on; zooming keeps it there, a pan moves it once, and Cancel hands
 * the view back. Where the target is on screen is worked out here from the view's own camera, not
 * from what PinnedView stored.
 *
 * <p>The layers' decoded frames are not reachable headless, so the target's time here is the view's
 * viewpoint time, which is what CMETracker.pin falls back on with no layer showing.
 *
 * <p>Run: java -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.display.PinnedViewCheck
 */
public final class PinnedViewCheck {

    private static final long HOUR = 3_600_000L;
    private static final long T0 = new JHVTime("2026-04-24T00:00:00").milli;
    private static final int W = 900, H = 600;
    private static final double PIXEL = 1e-6;
    private static final Viewport VP = new Viewport(0, 0, 0, W, H, H);

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    // A comet's kind of track: in from 28 to 7 solar radii and out again, sweeping 150 degrees of position angle.
    private static double radius(double milli) {
        double h = (milli - T0) / HOUR;
        return Math.hypot(7, 27 * (h - 24) / 24);
    }

    private static double angle(double milli) {
        return ((40 - 150 * (milli - T0) / HOUR / 48) % 360 + 360) % 360;
    }

    // The observer turns with the Sun and swings in latitude between frames, as a real one does.
    private static Position observer(long milli) {
        double h = (milli - T0) / (double) HOUR;
        return new Position(new JHVTime(milli), 213, Math.toRadians(-0.55 * h), Math.toRadians(-5 + 0.02 * h));
    }

    private static MapView view(MapMode mode, Position viewpoint) {
        MapScale scale = switch (mode) {
            case Helioradial -> Display.isHelioradial3D() ? MapScale.boxCoxRadial(Display.fullWarpFieldRadius()) : Display.warpScale();
            case HelioradialUnrolled -> Display.warpScale();
            case HPC -> MapScale.hpc(8 * VP.aspect, 8); // about C3's field, in degrees
            default -> MapScale.ortho;
        };
        return mode.createMapView(Display.getCamera(), viewpoint, GridType.Viewpoint, new MapScale[]{scale});
    }

    /** The target's screen pixel as this view would draw it. */
    private static Vec2 pixel(MapView view, long milli) {
        double r = radius(milli), pa = Math.toRadians(angle(milli));
        double x, y;
        if (view.isHelioradialUnrolled()) {
            x = (view.scale(VP).toUnitX(Math.toDegrees(pa)) - 0.5) * VP.aspect;
            y = view.scale(VP).toUnitY(r) - 0.5;
        } else if (view.isHpc()) { // seen face on: the angles of a point of the plane of sky
            double d = view.viewpoint().distance, px = PolarBasis.x(r, pa), py = PolarBasis.y(r, pa);
            x = (view.scale(VP).toUnitX(Math.toDegrees(Math.atan2(px, d))) - 0.5) * VP.aspect;
            y = view.scale(VP).toUnitY(Math.toDegrees(Math.atan2(py, Math.hypot(px, d)))) - 0.5;
        } else {
            double rho = r;
            if (view.isHelioradial()) // flat: half the unit disk; 3D: solar radii of the warped surface
                rho = view.scale(VP).toUnitY(r) * (view.rendersIn3D() ? view.scale(VP).warpOuterRadius() : 0.5);
            Vec3 at = new Vec3(PolarBasis.x(rho, pa), PolarBasis.y(rho, pa), 0);
            if (view.rendersIn3D())
                at = view.dragRotation().rotateVector(at);
            x = at.x;
            y = at.y;
        }
        double width = view.cameraWidth(VP);
        return new Vec2(W * (0.5 + (x + view.cameraTranslationX()) / (width * VP.aspect)),
                H * (0.5 - (y + view.cameraTranslationY()) / width));
    }

    private static MapView draw(MapMode mode, long milli) {
        MapView view = view(mode, observer(milli));
        PinnedView.hold(view, VP, view.viewpoint(), radius(milli), angle(milli));
        return view;
    }

    private static double off(Vec2 a, Vec2 b) {
        return Math.hypot(a.x - b.x, a.y - b.y);
    }

    /** The farthest the target gets from {@code at} over the whole pass, in pixels. */
    private static double drift(MapMode mode, Vec2 at) {
        double worst = 0;
        for (long t = T0; t <= T0 + 48 * HOUR; t += HOUR / 5)
            worst = Math.max(worst, off(pixel(draw(mode, t), t), at));
        return worst;
    }

    private static void holdsIn(String what, MapMode mode) {
        Display.mode = mode;
        Camera camera = Display.getCamera();
        camera.setTranslation(0, 0);
        VP.zoom = 1;

        // The setup is real: without the pin the target crosses a good part of the screen.
        Vec2 a = pixel(view(mode, observer(T0 + 20 * HOUR)), T0 + 20 * HOUR), b = pixel(view(mode, observer(T0 + 30 * HOUR)), T0 + 30 * HOUR);
        expect(what + ": unpinned, the target moves " + Math.round(off(a, b)) + " px in ten hours", off(a, b) > 25);

        // Framed by the user at T0 + 20 h, off the centre: it stays on that pixel.
        double width = view(mode, observer(T0)).cameraWidth(VP);
        camera.setTranslation(camera.getTranslationX() + 0.05 * width, camera.getTranslationY() - 0.03 * width);
        Vec2 framed = pixel(view(mode, observer(T0 + 20 * HOUR)), T0 + 20 * HOUR);
        PinnedView.begin();
        double tx = camera.getTranslationX(), ty = camera.getTranslationY();
        draw(mode, T0 + 20 * HOUR);
        double drift = drift(mode, framed);
        expect(String.format("%s: pinned, it stays on the pixel it was framed at (worst %.1e px)", what, drift), drift < PIXEL);

        VP.zoom = 0.4;
        double zoomed = drift(mode, framed);
        expect(String.format("%s: a zoom goes about the target (worst %.1e px)", what, zoomed), zoomed < PIXEL);

        // A pan between two frames moves the target by the pan and by nothing else.
        double px = 0.1 * VP.zoom * width;
        camera.setTranslation(camera.getTranslationX() + px, camera.getTranslationY());
        double panned = drift(mode, new Vec2(framed.x + 0.1 * H, framed.y));
        expect(String.format("%s: a pan moves where it is held, once (worst %.1e px)", what, panned), panned < PIXEL);

        PinnedView.restore();
        expect(what + ": restore gives back the pan from before the pin", camera.getTranslationX() == tx && camera.getTranslationY() == ty);
        VP.zoom = 1;

        // Off the screen when the pin starts: brought to the centre.
        camera.setTranslation(5 * width, 0);
        PinnedView.begin();
        double centred = drift(mode, new Vec2(W / 2., H / 2.));
        expect(String.format("%s: a target off the screen is centred (worst %.1e px)", what, centred), centred < PIXEL);
        PinnedView.restore();
        camera.setTranslation(0, 0);
    }

    // Through CMETracker, as the panels and commands use it.
    private static void tracker() {
        Layers.setPlaceholderMasterTimes(java.util.stream.IntStream.rangeClosed(0, 48).mapToObj(i -> new JHVTime(T0 + i * HOUR)).toList());
        Camera camera = Display.getCamera();
        Display.setMapMode(MapMode.Orthographic);
        Display.setWarpLambda(0.5);
        Display.setWarpOuterRadius(20);
        camera.setTranslation(1, 2);

        Player.setTime(new JHVTime(T0 + 20 * HOUR));
        CMETracker.stop();
        CMETracker.setMode(CMETracker.Mode.PIN);
        CMETracker.enter(PinnedViewCheck::radius, T0 + 3 * HOUR);
        expect("a target in the field keeps the frame the user is on", Player.getTime().milli == T0 + 20 * HOUR);
        expect("and Orthographic stays", ViewState.getProjection() == MapMode.Orthographic);
        CMETracker.track(PinnedViewCheck::radius, PinnedViewCheck::angle);
        CMETracker.pin(view(MapMode.Orthographic, observer(Player.getTime().milli)));
        double before = camera.getTranslationX();
        Player.setTime(new JHVTime(T0 + 30 * HOUR));
        expect("the clock moving does not move the view under the old picture", camera.getTranslationX() == before);
        expect("nothing is left easing, so an export does not wait", CMETracker.isSettled());
        CMETracker.pin(view(MapMode.Orthographic, observer(T0 + 30 * HOUR)));
        expect("drawing the new picture does", camera.getTranslationX() != before);
        expect("the pin leaves the warp and the crop alone", Display.getWarpLambda() == 0.5 && Display.getWarpOuterRadius() == 20);

        Display.setWarpLambda(0.25); // the user's, while pinned
        CMETracker.cancel();
        expect("cancel gives back the pan (" + camera.getTranslationX() + ", " + camera.getTranslationY() + ")",
                camera.getTranslationX() == 1 && camera.getTranslationY() == 2);
        expect("cancel keeps a warp the user set while pinned", Display.getWarpLambda() == 0.25 && Display.getWarpOuterRadius() == 20);

        // Warp, then Pin on the same target: Cancel still goes back to before the first track.
        Display.setWarpLambda(0.5);
        CMETracker.setMode(CMETracker.Mode.WARP);
        CMETracker.track(milli -> 8, milli -> 0);
        expect("the warp track moves lambda", Display.getWarpLambda() != 0.5);
        CMETracker.stop();
        CMETracker.setMode(CMETracker.Mode.PIN);
        CMETracker.track(PinnedViewCheck::radius, PinnedViewCheck::angle);
        CMETracker.pin(view(MapMode.Orthographic, observer(T0 + 30 * HOUR)));
        CMETracker.cancel();
        expect("cancel after Warp then Pin restores lambda from before both (" + Display.getWarpLambda() + ")", Display.getWarpLambda() == 0.5);

        // A front that has not left the Sun yet: jump to its onset.
        Player.setTime(new JHVTime(T0 + 5 * HOUR));
        CMETracker.enter(CMETracker.constantSpeed(500, T0 + 10 * HOUR), T0 + 10 * HOUR);
        expect("a target not in the field yet is jumped to", Player.getTime().milli == T0 + 10 * HOUR);

        // hold_after: the view stops, the front runs on.
        CMETracker.track(500, T0 + 10 * HOUR, 90);
        CMETracker.setHold(T0 + 20 * HOUR);
        CMETracker.pin(view(MapMode.Orthographic, observer(T0 + 20 * HOUR)));
        double held = camera.getTranslationX();
        CMETracker.pin(view(MapMode.Orthographic, observer(T0 + 30 * HOUR)));
        expect("after hold_after the view stays put", Math.abs(camera.getTranslationX() - held) < 1e-9);

        // Measuring the front hands the pin a better height: the view goes to that one, and back.
        CMETracker.setHold(Double.POSITIVE_INFINITY);
        CMETracker.pin(view(MapMode.Orthographic, observer(T0 + 20 * HOUR)));
        CMETracker.follow(milli -> CMETracker.constantSpeed(500, T0 + 10 * HOUR).applyAsDouble(milli) + 2);
        CMETracker.pin(view(MapMode.Orthographic, observer(T0 + 20 * HOUR)));
        expect("a front measured 2 solar radii further out is the one held", Math.abs(Math.abs(camera.getTranslationX() - held) - 2) < 1e-9);
        CMETracker.follow(CMETracker.constantSpeed(500, T0 + 10 * HOUR));
        CMETracker.pin(view(MapMode.Orthographic, observer(T0 + 20 * HOUR)));
        expect("and the catalogue's again when that is dropped", Math.abs(camera.getTranslationX() - held) < 1e-9);
        CMETracker.cancel();
        camera.setTranslation(0, 0);
        Display.setWarpOuterRadius(0);
        Display.setWarpLambda(0);
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        System.setProperty("user.home", java.nio.file.Files.createTempDirectory("pinned-view-check").toString());
        Platform.init();
        org.helioviewer.jhv.io.Directories.createCacheDirs();
        AppInit.loadSpice();

        SwingUtilities.invokeAndWait(() -> {
            Display.fieldRadius = () -> 30; // stands in for the loaded field
            Display.getCamera().setFOV(2 * Math.atan2(32, 213), observer(T0)); // C3's field, as the fit to a loaded layer sets it
            holdsIn("Orthographic", MapMode.Orthographic);
            Display.setWarpOuterRadius(20);
            holdsIn("Orthographic with a crop", MapMode.Orthographic);
            Display.setWarpOuterRadius(0);
            Display.getCamera().rotateDragRotation(Quat.createXY(0.3, -0.5));
            holdsIn("Orthographic, turned", MapMode.Orthographic);
            Display.getCamera().resetDragRotation();
            Display.getCamera().setFOV(2 * Math.atan2(0.5, 213), observer(T0)); // a flat map's page is one unit high
            holdsIn("HPC", MapMode.HPC);
            Display.setWarpLambda(1);
            holdsIn("Helioradial, no warp", MapMode.Helioradial);
            Display.setWarpLambda(0);
            holdsIn("Helioradial, warped", MapMode.Helioradial);
            holdsIn("Helioradial Unrolled", MapMode.HelioradialUnrolled);
            Display.mode = MapMode.Orthographic;
            Display.setHelioradial3D(true);
            holdsIn("Helioradial in 3D, warped", MapMode.Helioradial);
            Display.mode = MapMode.Orthographic;
            Display.setHelioradial3D(false);
            for (MapMode mode : List.of(MapMode.Latitudinal, MapMode.ObserverSky))
                expect(mode + " is not pinned", !PinnedView.supports(mode));
            tracker();
        });

        System.out.println(failures == 0 ? "PinnedViewCheck: PASS" : "PinnedViewCheck: " + failures + " FAILURE(S)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private PinnedViewCheck() {}
}
