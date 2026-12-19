package org.helioviewer.jhv.identify;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.annotation.Nullable;
import javax.swing.Timer;

import org.helioviewer.jhv.display.Display;
import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.display.MapView;
import org.helioviewer.jhv.display.Viewport;
import org.helioviewer.jhv.math.Vec3;
import org.helioviewer.jhv.movie.ExportMovie;
import org.helioviewer.jhv.opengl.BufVertex;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.opengl.GL;
import org.helioviewer.jhv.opengl.GLRenderer;
import org.helioviewer.jhv.opengl.GLSLLine;
import org.helioviewer.jhv.opengl.GLSLWarp;
import org.helioviewer.jhv.opengl.GLText;
import org.helioviewer.jhv.opengl.Transform;

/**
 * A soft glow along the outline of the body the identifier names under the pointer, and a short
 * pulse outward from it when the pointer reaches something new. Both are switches in the Identify
 * panel, on by default.
 *
 * <p>The outline is the body's own perimeter, not a circle drawn round a point: the cone of sight
 * lines that grazes the body's limb, as seen by the observer of the layer that named it, put on the
 * screen by the forward map of the view ({@link IdentifyPins#locate}). So in every view the
 * identifier supports it follows the projection the imagery is drawn in: round in the orthographic
 * view, stretched where a helioradial or unrolled view stretches the sky. A body smaller than a
 * few pixels keeps that shape, enlarged about its centre until the glow can be seen.
 *
 * <p>Every point is placed by the forward map of the view mode ({@link SkyScreen#place}), closed
 * form and checked against the probe, so a frame of rings costs arithmetic and no solving. What is
 * expensive and does not depend on the view (the mark list, the ephemeris) is kept per frame time
 * in {@link MarkFrame}.
 *
 * <p>Three tiers, one draw path. Highlight All marks everything the view holds, but quietly: an
 * ambient mark is one thin, dim line with no halo, no pulse and no label, so a field of them stays
 * in the background. The mark under the pointer (hover) gets the full glow, the pulse and the
 * label; a clicked mark (selected) keeps the full glow at a steady brightness. A hovered or
 * selected mark replaces its ambient copy (they share a key), so it is never drawn twice.
 *
 * <p>The Sun is left out: on the disk it is under the pointer all the time, and a ring round the
 * whole Sun at every move would hide what the glow is for (judgement). Drawn objects (models,
 * the orbit plot, catalog events, stars) are not outlined yet; the event layer already highlights
 * the event under the pointer.
 *
 * <p>Screen pass only, like the label beside the pointer: never in a grab, an export or a recording.
 */
public final class IdentifyGlow {

    /** Points round each outline: smooth at any size a body reaches on screen (judgement). */
    static final int POINTS = 96;
    /** The smallest outline radius, in screen points, so a planet a pixel across still glows visibly (judgement). */
    static final double MIN_RADIUS = 7;
    /** How long the pulse runs, and how far it travels out from the outline in screen points (judgement). */
    static final long PULSE_MS = 650;
    static final double PULSE_TRAVEL = 16;
    /** The most outlines drawn at once for Highlight All: past it the page is a wall of rings (judgement). */
    static final int MAX_RINGS = 400;
    /** A body this small on the sky (0.2 arcsec) is a point: its ring is the minimum circle, with no limb to solve for. */
    private static final double POINT_RADIUS = 1e-6;
    /** Outlines broken where a projection's seam would draw a chord across the page. */
    private static final double SEAM_FRACTION = 0.25;

    /**
     * How loud a mark is. Ambient: every mark of Highlight All that is not under the pointer.
     * Hover: the object under the pointer. Selected: the clicked object, which is followed.
     */
    enum Tier { AMBIENT, HOVER, SELECTED }

    /**
     * One tier's look: the line widths (screen points) and alphas of its passes from wide to thin,
     * and the smallest outline radius in screen points.
     */
    record Style(double[] widths, int[] alphas, double minRadius) {
        boolean visible() {
            return widths.length > 0;
        }
    }

    /** The halo, the middle and the core of the glow, from wide and faint to thin and bright; the pulse follows (judgement). */
    static final Style LOUD = new Style(new double[]{9, 4.5, 1.6}, new int[]{38, 70, 200}, MIN_RADIUS);
    /** One thin dim line, a pixel across, on a ring no smaller than 4 points (judgement: quiet until the pointer comes near). */
    static final Style QUIET = new Style(new double[]{1}, new int[]{90}, 4);
    /** Nothing drawn. */
    static final Style NONE = new Style(new double[0], new int[0], MIN_RADIUS);
    /** A planet's symbol beside or in an ambient ring is this fraction of the usual size (judgement). */
    static final double AMBIENT_SYMBOL = 0.7;

    /**
     * What a ring of {@code tier} is drawn as. Ambient is always the thin line: Highlight All asked
     * for it. A hovered or selected ring is the full glow when Glow is on; with Glow off it keeps
     * the thin line under Highlight All (so it does not vanish when reached) and is not drawn
     * otherwise. Glow off never makes the whole page of Highlight All loud.
     */
    static Style styleFor(Tier tier, Flags f) {
        if (tier == Tier.AMBIENT)
            return QUIET;
        return f.glow() ? LOUD : f.all() ? QUIET : NONE;
    }

    /** Each planet's astronomical symbol; the SDF text atlas carries them (resources/sdf/charset). */
    static final Map<String, String> SYMBOLS = Map.of("Mercury", "☿", "Venus", "♀", "Earth", "♁", "Moon", "☽", "Mars", "♂",
            "Jupiter", "♃", "Saturn", "♄", "Uranus", "♅", "Neptune", "♆", "Pluto", "♇");

    /** The symbol for a mark that names a planet or the Moon, else null. */
    @Nullable
    static String symbol(Mark m) {
        if (m.kind() != Kind.PLANET && m.kind() != Kind.MOON)
            return null;
        int slash = m.key().indexOf('/');
        return SYMBOLS.get(slash < 0 ? m.key() : m.key().substring(0, slash));
    }

    private static final class State {
        String key = "";
        long pulseStart;
    }

    private static final State STATE = new State();
    private static final GLSLLine[] LINES = {new GLSLLine(true), new GLSLLine(true), new GLSLLine(true), new GLSLLine(true)};
    private static final BufVertex BUF = new BufVertex(4096);
    private static final Timer TICK = new Timer(33, e -> {
        if (!pulsing())
            ((Timer) e.getSource()).stop();
        DisplayController.display();
    });

    public static void init() {
        for (GLSLLine l : LINES)
            l.init();
    }

    public static void dispose() {
        for (GLSLLine l : LINES)
            l.dispose();
    }

    /** Each identification: start the pulse and redraw when what is named changes. */
    static void matched(List<Identifier.Match> matches, List<Drawn.Hit> drawn) {
        String key = key(matches, drawn);
        if (key.equals(STATE.key))
            return;
        STATE.key = key;
        if (!key.isEmpty() && IdentifySettings.pulse()) {
            STATE.pulseStart = System.currentTimeMillis();
            TICK.start();
        }
        if (IdentifySettings.glow() || IdentifySettings.pulse())
            DisplayController.display();
    }

    /** The bodies that get an outline, as one string, so a change of body can be told from a move over the same one. */
    static String key(List<Identifier.Match> matches) {
        StringBuilder sb = new StringBuilder();
        for (Identifier.Match m : outlined(matches))
            sb.append(m.body().name()).append('/').append(m.layer()).append(';');
        return sb.toString();
    }

    /** As {@link #key(List)}, with the drawn objects that carry an icon: a star, a comet, a cluster. */
    static String key(List<Identifier.Match> matches, List<Drawn.Hit> drawn) {
        StringBuilder sb = new StringBuilder(key(matches));
        for (Drawn.Hit h : drawn)
            if (h.mark() != null)
                sb.append(h.mark().key()).append(';');
        return sb.toString();
    }

    static List<Identifier.Match> outlined(List<Identifier.Match> matches) {
        List<Identifier.Match> out = new ArrayList<>();
        for (Identifier.Match m : matches)
            if (!m.body().name().equals("Sun"))
                out.add(m);
        return out;
    }

    /** 0 at the start of the pulse, 1 at its end; above 1 when there is none. */
    static double pulsePhase(long now, long start) {
        return start == 0 ? 2 : (now - start) / (double) PULSE_MS;
    }

    private static boolean pulsing() {
        return IdentifySettings.pulse() && pulsePhase(System.currentTimeMillis(), STATE.pulseStart) < 1;
    }

    /**
     * The limb of a body seen along unit sight line {@code centre} at angular radius {@code angR}
     * (radians): {@code n} unit sight lines, each that angle from the centre, once round.
     */
    static List<Vec3> limb(Vec3 centre, double angR, int n) {
        Vec3 c = Identifier.unit(centre);
        // Any axis not along the centre, then two directions square to it and to each other
        Vec3 a = Math.abs(c.x) < 0.9 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0);
        Vec3 u = Identifier.unit(Vec3.cross(c, a));
        Vec3 v = Vec3.cross(c, u);
        double ca = Math.cos(angR), sa = Math.sin(angR);
        List<Vec3> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            double t = 2 * Math.PI * i / n;
            double ct = Math.cos(t), st = Math.sin(t);
            out.add(new Vec3(ca * c.x + sa * (ct * u.x + st * v.x),
                    ca * c.y + sa * (ct * u.y + st * v.y),
                    ca * c.z + sa * (ct * u.z + st * v.z)));
        }
        return out;
    }

    /**
     * Points about {@code centre} pushed out so their mean distance from it is at least
     * {@code minRadius}, keeping the shape; null entries (off the page) stay null.
     */
    static List<double[]> atLeast(List<double[]> points, double[] centre, double minRadius) {
        double sum = 0;
        int count = 0;
        for (double[] p : points)
            if (p != null) {
                sum += Math.hypot(p[0] - centre[0], p[1] - centre[1]);
                count++;
            }
        double mean = count == 0 ? 0 : sum / count;
        if (count == 0 || mean >= minRadius)
            return points;
        List<double[]> out = new ArrayList<>(points.size());
        for (double[] p : points) {
            if (p == null) {
                out.add(null);
                continue;
            }
            double dx = p[0] - centre[0], dy = p[1] - centre[1];
            double r = Math.hypot(dx, dy);
            // A body under a pixel: its limb collapses on the centre, so lay the points on the circle
            if (mean < 1e-3 || r < 1e-6) {
                double t = 2 * Math.PI * out.size() / points.size();
                out.add(new double[]{centre[0] + minRadius * Math.cos(t), centre[1] + minRadius * Math.sin(t)});
            } else {
                double f = minRadius / mean;
                out.add(new double[]{centre[0] + dx * f, centre[1] + dy * f});
            }
        }
        return out;
    }

    /** {@code points} pushed out from {@code centre} by {@code by}, along each point's own radius. */
    static List<double[]> grown(List<double[]> points, double[] centre, double by) {
        List<double[]> out = new ArrayList<>(points.size());
        for (double[] p : points) {
            if (p == null) {
                out.add(null);
                continue;
            }
            double dx = p[0] - centre[0], dy = p[1] - centre[1];
            double r = Math.hypot(dx, dy);
            out.add(r < 1e-9 ? p : new double[]{p[0] + dx / r * by, p[1] + dy / r * by});
        }
        return out;
    }

    /**
     * One body's outline on the canvas, in canvas pixels, with its centre first; null when its
     * centre is not on the page.
     */
    @Nullable
    static List<double[]> outline(Viewport vp, MapView mv, Identifier.Target target, Vec3 centreDir, double angR, @Nullable double[] start) {
        double[] centre = IdentifyPins.locate(vp, mv, target, centreDir);
        return centre == null ? null : outlineAbout(vp, mv, target, centreDir, angR, centre);
    }

    private static List<double[]> outlineAbout(Viewport vp, MapView mv, Identifier.Target target, Vec3 centreDir, double angR, double[] centre) {
        List<double[]> out = new ArrayList<>(POINTS + 1);
        out.add(centre);
        if (angR < POINT_RADIUS) { // a point: atLeast lays the minimum circle about it
            for (int i = 0; i < POINTS; i++)
                out.add(centre);
            return out;
        }
        for (Vec3 d : limb(centreDir, angR, POINTS))
            out.add(IdentifyPins.locate(vp, mv, target, d));
        return out;
    }

    /**
     * The outline as drawn: {@link #outline}, with the centre first, and no smaller than
     * {@code minPx}. The centre is placed first and a body whose centre is off the page costs
     * nothing more. {@code start} is not needed any more and is ignored.
     */
    @Nullable
    static List<double[]> ring(Viewport vp, MapView mv, Identifier.Target target, Vec3 centreDir, double angR, @Nullable double[] start, double minPx) {
        double[] centre = IdentifyPins.locate(vp, mv, target, centreDir);
        if (centre == null)
            return null;
        // A body under minPx: solve its limb at an enlarged angle, so the error is not magnified with it
        for (int i = 0; angR >= POINT_RADIUS && i < 5; i++) {
            double r = 0;
            int n = 0;
            for (Vec3 d : limb(centreDir, angR, 4)) {
                double[] p = IdentifyPins.locate(vp, mv, target, d);
                if (p != null) {
                    r += Math.hypot(p[0] - centre[0], p[1] - centre[1]);
                    n++;
                }
            }
            if (n == 0 || r / n >= minPx)
                break;
            angR *= Math.min(1e4, 1.05 * minPx / Math.max(r / n, 0.2));
        }
        List<double[]> o = outlineAbout(vp, mv, target, centreDir, angR, centre);
        List<double[]> out = new ArrayList<>(o.size());
        out.add(o.getFirst());
        out.addAll(atLeast(o.subList(1, o.size()), o.getFirst(), minPx));
        return out;
    }

    /**
     * One outline on the page: its colour, its points, its centre, its tier (the hover pulse runs on {@link Tier#HOVER} only)
     * and the image layer whose observer placed it, which sets where in the layer stack it is drawn.
     */
    record Ring(int[] rgb, List<double[]> points, double[] centre, Tier tier, @Nullable String layer) {
        Ring(int[] rgb, List<double[]> points, double[] centre, Tier tier) {
            this(rgb, points, centre, tier, null);
        }
    }

    /** A planet's symbol on the page: where, in what colour, whether it stands in for the ring, and whether it is the quiet size. */
    record Glyph(String text, int[] rgb, double[] centre, boolean replaces, boolean ambient) {}

    /** What one frame puts on the page. */
    record Scene(List<Ring> rings, List<Glyph> glyphs) {}

    /** The Identify switches the glow reads, taken once at the top of a frame. */
    record Flags(boolean glow, boolean pulse, boolean all, boolean always, boolean instead) {}

    /** The hover's marks: the bodies named under the pointer (not the Sun) and the drawn objects that carry an icon. */
    static List<Mark> hoverMarks() {
        return marks(IdentifyHover.lastMatches(), IdentifyHover.lastDrawn());
    }

    /** The marks for an answer: the bodies named (not the Sun) and the drawn objects that carry an icon. */
    static List<Mark> marks(List<Identifier.Match> matches, List<Drawn.Hit> drawn) {
        boolean light = IdentifySettings.lightTime();
        List<Mark> out = new ArrayList<>();
        for (Identifier.Match m : outlined(matches))
            out.add(bodyMark(m.body(), m.layer(), Math.toRadians(m.angularRadius()), light));
        for (Drawn.Hit h : drawn)
            if (h.mark() != null)
                out.add(h.mark());
        return out;
    }

    static Mark bodyMark(Bodies.Body body, String layer, double angR, boolean light) {
        return new Mark(body.name() + '/' + layer, Kind.of(body), layer, observer -> Identifier.bodyDirection(body, observer, light), angR);
    }

    /** Every named thing the view holds: the bodies the imagery shows, named stars and the switched-on datasets. */
    static List<Mark> allMarks(Viewport vp, MapView mv, List<Identifier.Target> targets) {
        Identifier.Options options = Identifier.Options.fromSettings();
        Set<String> seen = new LinkedHashSet<>();
        List<Mark> out = new ArrayList<>();
        for (Identifier.Target t : targets)
            for (Identifier.Match m : Identifier.identifyOne(t, new Vec3(0, 0, -1), Math.PI, options)) // tolerance of pi: every body, with its qualifier
                if (m.qualifier() == Identifier.Qualifier.NONE && seen.add(m.body().name()))
                    out.add(bodyMark(m.body(), m.layer(), Math.toRadians(m.angularRadius()), options.lightTime()));
        out.addAll(Drawn.allMarks(vp, mv, targets.getFirst()));
        return out;
    }

    /** The frame's scene, built once (by the first layer to ask or the final pass) and dropped when the final pass is done. */
    private static final class Frame {
        Scene scene;
        Flags flags;
        double phase;
        double scale;
        final Set<String> placed = new LinkedHashSet<>(); // layers whose rings went down in the stack already
    }

    private static final Frame FRAME = new Frame();

    /** Builds the frame's scene if it is not built; false when nothing is to be drawn. */
    private static boolean prepare() {
        if (FRAME.scene != null)
            return true;
        if (!IdentifySettings.enabled() || ExportMovie.isRecording() || Layers.captureOnly != null)
            return false;
        IdentifyHover.follow(Display.getActiveViewport(), GLRenderer.getMapView()); // a selected object moves with time and the view
        IdentifyHover.refresh(Display.getActiveViewport(), GLRenderer.getMapView()); // so does the answer under a pointer that stood still
        double phase = pulsePhase(System.currentTimeMillis(), STATE.pulseStart);
        Flags f = new Flags(IdentifySettings.glow(), IdentifySettings.pulse() && phase < 1, IdentifySettings.highlightAll(),
                IdentifySettings.symbolsAlways(), IdentifySettings.symbolsInstead());
        if (!f.glow() && !f.pulse() && !f.all() && !f.always())
            return false;
        Viewport vp = Display.getActiveViewport(); // the scene the probes look through, as for the footer and pins
        MapView mv = GLRenderer.getMapView();
        FRAME.scale = Display.pixelScale[1];
        FRAME.scene = scene(vp, mv, IdentifyHover.targets(vp, mv), f, FRAME.scale);
        FRAME.flags = f;
        FRAME.phase = phase;
        return true;
    }

    /**
     * Draws the rings placed by {@code layer}'s observer right after that layer, so a ring sits
     * in the stack with its imagery: an opaque layer above hides it, a translucent one lets it
     * show through. Called by the layer loop on the GL thread; the final pass draws the rest.
     */
    public static void renderAfter(String layer, MapView mv, Viewport vp) {
        if (vp != Display.getActiveViewport() || !prepare() || FRAME.placed.contains(layer))
            return;
        List<Ring> mine = new ArrayList<>();
        for (Ring r : FRAME.scene.rings())
            if (layer.equals(r.layer()))
                mine.add(r);
        if (mine.isEmpty())
            return;
        FRAME.placed.add(layer);
        Viewport full = Display.fullViewport;
        GL.glViewport(full.x, full.yGL, full.width, full.height);
        GL.glDisable(GL.DEPTH_TEST); // the layer order is the occlusion here, not the depth buffer
        GLSLWarp.disable(); // pixel coordinates, never warped
        try {
            drawRings(full, mine, FRAME.flags, FRAME.phase, FRAME.scale);
        } finally {
            GL.glEnable(GL.DEPTH_TEST);
            GL.glViewport(vp.x, vp.yGL, vp.width, vp.height);
            if (mv.isHelioradial() && mv.rendersIn3D())
                GLSLWarp.enable(mv.scale(vp));
        }
    }

    /** Draws what the layer loop did not (rings of no layer, symbols), in the screen pass that recordings never capture. */
    public static void render(Viewport full) {
        try {
            if (!prepare())
                return;
            List<Ring> rest = new ArrayList<>();
            for (Ring r : FRAME.scene.rings())
                if (r.layer() == null || !FRAME.placed.contains(r.layer()))
                    rest.add(r);
            if (rest.isEmpty() && FRAME.scene.glyphs().isEmpty())
                return;
            drawRings(full, rest, FRAME.flags, FRAME.phase, FRAME.scale);
            drawGlyphs(full, FRAME.scene.glyphs(), FRAME.scale);
        } finally {
            FRAME.scene = null;
            FRAME.placed.clear();
        }
    }

    private static void drawRings(Viewport full, List<Ring> rings, Flags f, double phase, double scale) {
        if (rings.isEmpty())
            return;
        boolean pulse = f.pulse();
        // Bright for a moment when something new is reached, then steady; a selected object is steady throughout
        double boost = pulse ? 1 + 0.6 * (1 - phase) : 1;
        Map<Integer, List<Ring>> byColour = new LinkedHashMap<>();
        for (Ring r : rings)
            byColour.computeIfAbsent(r.rgb()[0] << 16 | r.rgb()[1] << 8 | r.rgb()[2], k -> new ArrayList<>()).add(r);
        Transform.pushProjection();
        Transform.setOrtho2DProjection(0, full.width, 0, full.height);
        Transform.pushView();
        Transform.setIdentityView();
        try {
            for (List<Ring> group : byColour.values()) {
                int[] rgb = saturate(group.getFirst().rgb(), IdentifySettings.boldSaturation());
                for (Tier tier : Tier.values()) {
                    Style style = styleFor(tier, f);
                    List<Ring> same = new ArrayList<>();
                    for (Ring r : group)
                        if (r.tier() == tier)
                            same.add(r);
                    if (!style.visible() || same.isEmpty())
                        continue;
                    double b = (tier == Tier.HOVER ? boost : 1) * IdentifySettings.boldOpacity();
                    double wm = IdentifySettings.boldWidth();
                    double shadow = IdentifySettings.boldShadow();
                    if (shadow > 0) // a dark outline under the colour so a mark stands out on a bright corona
                        draw(LINES[3], full, same, 0, new int[]{0, 0, 0}, (int) Math.min(255, 200 * shadow * Math.min(1, b)),
                                (style.widths()[0] + 3) * wm * scale);
                    for (int pass = 0; pass < style.widths().length; pass++)
                        draw(LINES[pass], full, same, 0, rgb, (int) Math.min(255, style.alphas()[pass] * b), style.widths()[pass] * wm * scale);
                }
                if (pulse) {
                    List<Ring> hovered = new ArrayList<>();
                    for (Ring r : group)
                        if (r.tier() == Tier.HOVER)
                            hovered.add(r);
                    double eased = 1 - Math.pow(1 - phase, 3);
                    int alpha = (int) (190 * Math.pow(1 - phase, 2));
                    if (!hovered.isEmpty())
                        draw(LINES[3], full, hovered, PULSE_TRAVEL * scale * eased, rgb, alpha, (2.5 - 1.5 * phase) * scale);
                }
            }
        } finally {
            Transform.popView();
            Transform.popProjection();
        }
    }

    /**
     * Where everything the glow draws lands on the page this frame: the hover's marks, and with
     * Highlight All or Always show planet symbols, every mark the view holds. The sky side (which
     * marks, where each is) comes from the frame's {@link MarkFrame}; the page side is one
     * {@link SkyScreen#place} per point.
     */
    static Scene scene(Viewport vp, MapView mv, List<Identifier.Target> targets, Flags f, double scale) {
        MarkFrame frame = MarkFrame.of(mv, targets);
        Map<String, Mark> marks = new LinkedHashMap<>();
        Set<String> hovered = new LinkedHashSet<>();
        Tier lit = IdentifyHover.selected() ? Tier.SELECTED : Tier.HOVER; // the marks the pointer answers are the selection when one is held
        Set<String> comets = new LinkedHashSet<>();
        for (Mark m : hoverMarks()) {
            marks.put(m.key(), m);
            hovered.add(m.key());
            if (m.kind() == Kind.COMET)
                comets.add(CometMarks.family(m));
        }
        for (String family : comets) // every ring of a hovered comet, asked of the source directly (no whole mark list)
            for (Mark m : CometMarks.familyMarks(family, vp, mv, targets)) {
                marks.putIfAbsent(m.key(), m);
                hovered.add(m.key());
            }
        if (f.all() || f.always()) {
            double crop = mv.isHelioradial() && IdentifySettings.highlightInsideCrop() ? Display.getWarpOuterRadius() : 0;
            for (Mark m : frame.marks(vp, mv, targets)) {
                if (crop > 0 && !hovered.contains(m.key())) { // what the pointer reaches is always answered
                    Identifier.Target t = m.layer() == null ? targets.getFirst() : byName(targets, m.layer());
                    Vec3 dir = t == null ? null : frame.direction(m, t);
                    if (dir != null && !insideCrop(dir, t.observer().distance, crop, Display.getSurfaceModel()))
                        continue;
                }
                marks.putIfAbsent(m.key(), m);
            }
        }
        List<Ring> rings = new ArrayList<>();
        List<Glyph> glyphs = new ArrayList<>();
        Map<Kind, int[]> colours = new java.util.EnumMap<>(Kind.class);
        for (Mark m : marks.values()) {
            if (rings.size() >= MAX_RINGS)
                break;
            Tier tier = hovered.contains(m.key()) ? lit : Tier.AMBIENT; // a hovered or selected mark replaces its ambient copy: same key
            boolean wantRing = tier != Tier.AMBIENT || f.all();
            String sym = symbol(m);
            boolean wantSym = sym != null && (f.always() || (f.instead() && wantRing));
            if (!wantRing && !wantSym)
                continue;
            Identifier.Target target = m.layer() == null ? targets.getFirst() : byName(targets, m.layer());
            if (target == null)
                continue;
            Vec3 dir = frame.direction(m, target);
            if (dir == null)
                continue;
            int[] own = CometStyle.rgbFor(m);
            int[] rgb = own != null ? own : colours.computeIfAbsent(m.kind(), IdentifySettings::iconRgb);
            boolean replaces = wantSym && f.instead() && wantRing;
            if (!wantRing || replaces) { // only the centre is needed: a symbol stands where the ring would
                double[] c = IdentifyPins.locate(vp, mv, target, dir);
                if (c != null && wantSym)
                    glyphs.add(new Glyph(sym, rgb, c, replaces, tier == Tier.AMBIENT));
                continue;
            }
            List<double[]> o = ring(vp, mv, target, dir, m.angularRadius(), null, styleFor(tier, f).minRadius() * scale);
            if (o == null)
                continue;
            double[] c = o.getFirst();
            rings.add(new Ring(rgb, o.subList(1, o.size()), c, tier, target.name()));
            if (m.kind() == Kind.COMET && IdentifySettings.cometGlyph())
                rings.addAll(cometGlyph(rgb, c, tier, scale, meanRadius(o.subList(1, o.size()), c), target.name()));
            if (wantSym)
                glyphs.add(new Glyph(sym, rgb, c, false, tier == Tier.AMBIENT));
        }
        return new Scene(rings, glyphs);
    }

    /**
     * Whether a sight line from an observer {@code observerDistance} from the Sun meets the
     * imagery's surface within the Crop. {@code dir} is in the observer's frame, which looks down
     * -z at the Sun. The surface radius is the heliocentric distance the warp mesh uses, so this
     * cuts where the picture is cut. Pure, for IdentifyCropCheck.
     */
    static boolean insideCrop(Vec3 dir, double observerDistance, double crop, org.helioviewer.jhv.display.SurfaceModel surface) {
        double len = Math.sqrt(dir.x * dir.x + dir.y * dir.y + dir.z * dir.z);
        if (len == 0 || crop <= 0)
            return true;
        double elongation = Math.acos(Math.clamp(-dir.z / len, -1, 1));
        return surface.heliocentricRadius(elongation, observerDistance) <= crop;
    }

    /**
     * A comet's tail at {@code c}: three strokes trailing to the lower left from the selection
     * circle of radius {@code radius} (the ring itself is the head), like the meteor icon of the
     * Track Comet panel, so the ring reads as the same circle with a tail. Strokes are two-point
     * rings (out and back), so they take the tier's glow and pulse like any outline. The tail
     * direction is fixed on the page, a symbol and not the comet's real tail.
     */
    static List<Ring> cometGlyph(int[] rgb, double[] c, Tier tier, double scale, double radius) {
        return cometGlyph(rgb, c, tier, scale, radius, null);
    }

    static List<Ring> cometGlyph(int[] rgb, double[] c, Tier tier, double scale, double radius, @Nullable String layer) {
        List<Ring> out = new ArrayList<>();
        for (List<double[]> stroke : cometGlyphStrokes(c, scale, radius))
            out.add(new Ring(rgb, stroke, c, tier, layer));
        return out;
    }

    /**
     * The tail strokes in page coordinates (y down), two points each: from the circle of
     * {@code radius} around {@code c} outward. Public because a comet layer draws the same tail
     * on its own rings, which this glow does not draw.
     */
    public static List<List<double[]>> cometGlyphStrokes(double[] c, double scale, double radius) {
        List<List<double[]>> out = new ArrayList<>();
        double[][] tails = {{0, 10}, {-3.5, 6.5}, {3.5, 6.5}}; // {sideways offset, length beyond the circle} in points
        double ux = -Math.sqrt(0.5), uy = Math.sqrt(0.5); // toward the lower left on the page (y down)
        for (double[] t : tails) {
            double side = Math.copySign(Math.min(Math.abs(t[0]) * scale, radius * 0.9), t[0]); // a tail line stays inside the circle
            double ox = c[0] - uy * side, oy = c[1] + ux * side; // on the line parallel to the axis
            double start = Math.sqrt(Math.max(0, radius * radius - side * side)); // where that line meets the circle
            double[] a = {ox + ux * start, oy + uy * start};
            double[] b = {ox + ux * (start + t[1] * scale), oy + uy * (start + t[1] * scale)};
            out.add(List.of(a, b));
        }
        return out;
    }

    /** The mean distance of a ring's points from {@code c}, ignoring points off the page. */
    static double meanRadius(List<double[]> ring, double[] c) {
        double sum = 0;
        int n = 0;
        for (double[] p : ring)
            if (p != null) {
                sum += Math.hypot(p[0] - c[0], p[1] - c[1]);
                n++;
            }
        return n == 0 ? 0 : sum / n;
    }

    /** {@code rgb} with its saturation multiplied by {@code factor} (1 keeps it). */
    public static int[] saturate(int[] rgb, double factor) {
        if (factor == 1)
            return rgb;
        float[] hsb = java.awt.Color.RGBtoHSB(rgb[0], rgb[1], rgb[2], null);
        int v = java.awt.Color.HSBtoRGB(hsb[0], (float) Math.min(1, hsb[1] * factor), hsb[2]);
        return new int[]{v >> 16 & 255, v >> 8 & 255, v & 255};
    }

    /** The symbols, in the label's text pass: centred on the body when they stand in for the ring, else just beside it. */
    private static void drawGlyphs(Viewport full, List<Glyph> glyphs, double scale) {
        for (Glyph g : glyphs) {
            double factor = g.ambient() ? AMBIENT_SYMBOL : 1;
            double beside = (g.ambient() ? QUIET.minRadius() : MIN_RADIUS) * scale;
            float[] size = GLText.floatTextSize(g.text(), factor);
            double cx = g.centre()[0] - full.x, cy = g.centre()[1] - full.yAWT;
            double x = g.replaces() ? cx - size[0] / 2 : cx + beside + 3;
            double y = g.replaces() ? cy + size[1] * 0.35 : cy - beside * 0.3;
            float[] c = {g.rgb()[0] / 255f, g.rgb()[1] / 255f, g.rgb()[2] / 255f, g.ambient() ? 0.8f : 1};
            GLText.drawTextFloat(full, List.of(g.text()), List.of(c), (int) Math.round(x), (int) Math.round(y), factor);
        }
    }

    private static void draw(GLSLLine line, Viewport full, List<Ring> rings, double grow, int[] rgb, int alpha, double widthPx) {
        if (alpha <= 0)
            return;
        byte[] col = {(byte) rgb[0], (byte) rgb[1], (byte) rgb[2], (byte) alpha};
        BUF.clear();
        double seam = SEAM_FRACTION * Math.max(full.width, full.height);
        for (Ring r : rings)
            putRing(full, grow > 0 ? grown(r.points(), r.centre(), grow) : r.points(), col, seam);
        line.upload(BUF);
        if (full.height > 0)
            line.renderLine(full, widthPx / full.height);
    }

    /** One closed ring as polyline runs, broken at points off the page and at seam-sized jumps. */
    private static void putRing(Viewport full, List<double[]> ring, byte[] col, double seam) {
        int n = ring.size();
        // Start just after a gap if there is one, so a broken ring is not joined across it
        int start = 0;
        boolean closed = true;
        for (int i = 0; i < n; i++)
            if (ring.get(i) == null) {
                start = (i + 1) % n;
                closed = false;
                break;
            }
        double[] prev = null;
        boolean open = false;
        for (int k = 0; k < (closed ? n + 1 : n); k++) {
            double[] p = ring.get((start + k) % n);
            if (p == null || (prev != null && Math.hypot(p[0] - prev[0], p[1] - prev[1]) > seam)) {
                if (open)
                    BUF.endLine();
                open = false;
                prev = p;
                if (p == null)
                    continue;
            }
            // Canvas pixels (AWT, y down) to the full viewport's GL frame (y up)
            float x = (float) (p[0] - full.x), y = (float) (full.height - (p[1] - full.yAWT));
            if (open)
                BUF.putVertex(x, y, 0, 1, col);
            else {
                BUF.startLine(x, y, 0, 1, col);
                open = true;
            }
            prev = p;
        }
        if (open)
            BUF.endLine();
    }

    @Nullable
    private static Identifier.Target byName(List<Identifier.Target> targets, String name) {
        for (Identifier.Target t : targets)
            if (t.name().equals(name))
                return t;
        return null;
    }

    private IdentifyGlow() {}
}
