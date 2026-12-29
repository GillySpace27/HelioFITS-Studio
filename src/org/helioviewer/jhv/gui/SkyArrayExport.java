package org.helioviewer.jhv.gui;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.helioviewer.jhv.astronomy.Position;
import org.helioviewer.jhv.astronomy.Sun;
import org.helioviewer.jhv.display.Display;
import org.helioviewer.jhv.display.MapMode;
import org.helioviewer.jhv.display.MapView;
import org.helioviewer.jhv.display.Viewport;
import org.helioviewer.jhv.image.ImageDisplaySettings;
import org.helioviewer.jhv.io.Directories;
import org.helioviewer.jhv.io.FitsExport;
import org.helioviewer.jhv.io.NetFileCache;
import org.helioviewer.jhv.io.PythonHandoff;
import org.helioviewer.jhv.io.SkyArray;
import org.helioviewer.jhv.io.UseFits;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.ImageLayers;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.metadata.FitsMetaData;
import org.helioviewer.jhv.metadata.MetaData;
import org.helioviewer.jhv.movie.InstrumentCredit;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.opengl.GLRenderer;
import org.helioviewer.jhv.view.View;

/**
 * Layers &gt; Array for Python, the half that reads the scene: which layers, which of their frames and
 * which part of the sky go into a {@link SkyArray}. Everything here runs on the event thread.
 */
public final class SkyArrayExport {

    /** Longest side, in pixels. */
    public static final int MIN_SIDE = 16, MAX_SIDE = 8192, DEFAULT_SIDE = 2048;

    /**
     * Images from places further apart than this, in degrees about the Sun, do not share a plane of the
     * sky. A judgement: Earth, Earth orbit and L1 are well inside it, the STEREO and Solar Orbiter
     * vantage points usually well outside.
     */
    static final double MAX_VANTAGE_DEG = 2;

    public enum Field {VIEW, ALL, RADIUS}

    /** @param radius half the side of a square about Sun centre, solar radii, for {@link Field#RADIUS} */
    public record Options(boolean flat, int longSide, Field field, double radius, boolean movie, boolean perSecond, boolean originals) {
        public Options {
            if (longSide < MIN_SIDE || longSide > MAX_SIDE)
                throw new IllegalArgumentException("the longer side is from " + MIN_SIDE + " to " + MAX_SIDE + " pixels, not " + longSide);
            if (field == Field.RADIUS && !(radius > 0 && radius < 1e4))
                throw new IllegalArgumentException("the field's radius is a number of solar radii above 0");
        }
    }

    /** Makes the folder an export starting now goes to. Never one that is already there: a script can start two in one second. */
    public static Path folder() throws IOException {
        return folder(Path.of(Directories.EXPORTS.getPath()), "array-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC).format(Instant.now()));
    }

    static Path folder(Path parent, String name) throws IOException {
        Files.createDirectories(parent);
        for (int n = 1; ; n++)
            try {
                return Files.createDirectory(parent.resolve(n == 1 ? name : name + "-" + n));
            } catch (FileAlreadyExistsException e) { // the next number
                if (n > 1000)
                    throw e;
            }
    }

    /** What the scene gives for these options. IllegalStateException, with what to do about it, when the active layer cannot be used. */
    public static SkyArray.Request request(Options o) {
        ImageLayer active = Layers.getActiveImageLayer();
        if (active == null || !active.hasPixels())
            throw new IllegalStateException("Select an image layer first.");
        List<String> leftOut = new ArrayList<>();
        SkyArray.Layer first = layer(active, leftOut);
        if (first == null)
            throw new IllegalStateException(PythonHandoff.refusal(UseFits.applies(active.getView()), active.getSourceUris()));
        if (surfaceMap(active.getMetaData()))
            throw new IllegalStateException("The selected layer is a map of the solar surface, not an image of the sky. Select an image layer.");
        leftOut.clear();

        List<SkyArray.Layer> layers = new ArrayList<>();
        int reference = 0;
        for (ImageLayer layer : Layers.getImageLayers()) {
            if (layer != active && !layer.isEnabled())
                continue;
            String name = layer.getName();
            if (!layer.hasPixels()) {
                leftOut.add(name + " is left out: it has not loaded");
                continue;
            }
            if (surfaceMap(layer.getMetaData())) {
                leftOut.add(name + " is left out: it is a map of the solar surface, not an image of the sky");
                continue;
            }
            Position a = active.getMetaData().getViewpoint(), b = layer.getMetaData().getViewpoint();
            double apart = apart(a, Sun.getEarth(a.time), b, Sun.getEarth(b.time));
            if (apart > MAX_VANTAGE_DEG) {
                leftOut.add(String.format(Locale.ROOT, "%s is left out: it was seen from %.0f degrees away from the selected layer, so the two do not line up on one plane of the sky",
                        name, apart));
                continue;
            }
            SkyArray.Layer l = layer(layer, leftOut);
            if (l == null) {
                leftOut.add(name + " is left out: it has no FITS files on this computer");
                continue;
            }
            if (layer == active)
                reference = layers.size();
            layers.add(l);
        }

        View view = active.getView();
        List<Long> times = new ArrayList<>();
        if (o.movie) {
            long from = Player.getPlaybackFirstTime(), to = Player.getPlaybackLastTime();
            Set<Long> skipped = active.getSkippedFrames();
            for (SkyArray.Frame f : layers.get(reference).frames())
                if ((to <= from || f.milli() >= from && f.milli() <= to) && !skipped.contains(f.milli()))
                    times.add(f.milli());
        }
        if (times.isEmpty())
            times.add(view.getFrameTime(view.getCurrentFrameNumber()).milli);
        return new SkyArray.Request(grid(o), layers, reference, times, o.flat, o.perSecond, o.originals, leftOut);
    }

    /** The layer's frames that are FITS files on this computer, or null when none is. */
    @javax.annotation.Nullable
    private static SkyArray.Layer layer(ImageLayer layer, List<String> notes) {
        View view = layer.getView();
        List<SkyArray.Frame> frames = new ArrayList<>();
        int total = view.getMaximumFrameNumber() + 1;
        for (int i = 0; i < total; i++) {
            String key = view.frameKey(i);
            if (key == null)
                continue;
            List<File> file;
            try {
                file = FitsExport.fitsFiles(List.of(URI.create(key)), NetFileCache::cachedFile);
            } catch (IllegalArgumentException e) { // not a file's address
                continue;
            }
            if (!file.isEmpty())
                frames.add(new SkyArray.Frame(view.getFrameTime(i).milli, file.getFirst()));
        }
        if (frames.isEmpty())
            return null;
        if (frames.size() < total)
            notes.add((total - frames.size()) + " of " + layer.getName() + "'s " + total + " frames are not FITS files on this computer yet, and are not in the array");
        ImageDisplaySettings s = layer.getDisplaySettings();
        SkyArray.Mask mask = new SkyArray.Mask(s.getInnerMask(), s.getOuterMask(), 0, 0, -1,
                Math.toRadians(s.getSectorCenter()), Math.toRadians(s.getSectorWidth() / 2));
        return new SkyArray.Layer(new FitsExport.Layer(layer.getId(), layer.getName(), InstrumentCredit.key(layer)),
                layer.getProcessingSettings().fitsParameters(), mask, frames);
    }

    private static boolean surfaceMap(MetaData m) {
        return m instanceof FitsMetaData f && f.getWcsHeader().projection.isSurfaceMap();
    }

    /**
     * The angle at Sun centre between two observers, degrees, each taken from Earth's place at its own time:
     * a Position's longitude is Carrington's, which turns 13 degrees a day, so two frames from Earth hours
     * apart would otherwise count as two places.
     */
    static double apart(Position a, Position earthA, Position b, Position earthB) {
        double lonA = a.lon - earthA.lon, latA = a.lat - earthA.lat, lonB = b.lon - earthB.lon, latB = b.lat - earthB.lat;
        double cos = Math.sin(latA) * Math.sin(latB) + Math.cos(latA) * Math.cos(latB) * Math.cos(lonA - lonB);
        return Math.toDegrees(Math.acos(Math.clamp(cos, -1, 1)));
    }

    private static SkyArray.Grid grid(Options o) {
        double r = o.radius;
        if (o.field != Field.RADIUS) {
            r = ImageLayers.getLargestRadialSize();
            if (o.field == Field.VIEW && Display.mode == MapMode.Orthographic) {
                MapView mv = GLRenderer.getMapView();
                Viewport vp = Display.getActiveViewport();
                return viewGrid(mv.cameraWidth(vp), vp.aspect, mv.cameraTranslationX(), mv.cameraTranslationY(), o.longSide);
            }
            if (o.field == Field.VIEW && (Display.mode == MapMode.Helioradial || Display.mode == MapMode.HelioradialUnrolled))
                r = Math.min(r, Display.effectiveWarpOuterRadius()); // the Crop
        }
        return SkyArray.Grid.of(-r, r, -r, r, o.longSide);
    }

    /** The field an orthographic viewport shows: ViewportMath.computeUpX and computeUpY at its edges. {@code height} is the camera's width, which spans the viewport's height. */
    static SkyArray.Grid viewGrid(double height, double aspect, double tx, double ty, int longSide) {
        double halfW = height * aspect / 2, halfH = height / 2;
        return SkyArray.Grid.of(-halfW - tx, halfW - tx, -halfH - ty, halfH - ty, longSide);
    }

    private SkyArrayExport() {}
}
