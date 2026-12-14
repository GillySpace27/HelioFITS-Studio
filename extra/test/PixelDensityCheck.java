package org.helioviewer.jhv.display;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.io.CommandLine;
import org.helioviewer.jhv.io.Directories;
import org.json.JSONObject;

/**
 * The pixel-density overlay (View > Show Pixel Density): the shader's colour ramp is the legend's,
 * a study row can switch the map on for one picture without changing the setting, and -export takes
 * exr, which is how a density map leaves the program as numbers.
 *
 * <p>The ramp is written twice, once in imageCommon.frag and once in PixelDensity for the legend
 * drawn on the CPU; this reads the shader source and compares, so the two cannot drift. An optional
 * argument names another copy of the shader to read (how the check was shown to fail).
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.display.PixelDensityCheck
 */
public final class PixelDensityCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("user.home", Files.createTempDirectory("hfs-pixel-density").toString());
        Platform.init();
        Directories.createPersistentDirs();
        Directories.createCacheDirs();
        org.helioviewer.jhv.app.AppInit.loadSpice(); // a study view reaches the camera, which reaches Sun and SPICE

        String frag = Files.readString(Path.of(args.length > 0 ? args[0] : "resources/glsl/imageCommon.frag"));
        shaderRamp(frag);
        colourRamp();
        studyRow();
        exportFormat();

        System.out.println(failures == 0 ? "PixelDensityCheck: ok" : "PixelDensityCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static List<Double> numbers(String text) {
        List<Double> out = new ArrayList<>();
        Matcher m = Pattern.compile("-?\\d+\\.\\d*").matcher(text);
        while (m.find())
            out.add(Double.parseDouble(m.group()));
        return out;
    }

    /** The body of the GLSL declaration {@code name = ...;}, comments removed. */
    private static String declaration(String frag, String name) {
        Matcher m = Pattern.compile(Pattern.quote(name) + "\\s*=\\s*([^;]*);", Pattern.DOTALL).matcher(frag);
        return m.find() ? m.group(1).replaceAll("//[^\n]*", "") : "";
    }

    private static boolean channelsMatch(List<Double> got, int offset, int rgb) {
        if (got.size() < offset + 3)
            return false;
        for (int c = 0; c < 3; c++) {
            double want = ((rgb >> (16 - 8 * c)) & 0xff) / 255.;
            if (Math.abs(got.get(offset + c) - want) > 0.00006) // written to 4 decimals
                return false;
        }
        return true;
    }

    private static void shaderRamp(String frag) {
        List<Double> stops = numbers(declaration(frag, "DENSITY_STOPS"));
        boolean same = stops.size() == PixelDensity.STOPS.length;
        for (int i = 0; same && i < stops.size(); i++)
            same = stops.get(i) == PixelDensity.STOPS[i];
        expect("the shader's DENSITY_STOPS are PixelDensity.STOPS, got " + stops, same);

        List<Double> colours = numbers(declaration(frag, "DENSITY_COLOURS"));
        same = colours.size() == 3 * PixelDensity.COLOURS.length;
        for (int i = 0; same && i < PixelDensity.COLOURS.length; i++)
            same = channelsMatch(colours, 3 * i, PixelDensity.COLOURS[i]);
        expect("the shader's DENSITY_COLOURS are PixelDensity.COLOURS, got " + colours, same);

        List<Double> rim = numbers(declaration(frag, "DENSITY_RIM"));
        expect("the shader's DENSITY_RIM is PixelDensity.RIM, got " + rim, rim.size() == 3 && channelsMatch(rim, 0, PixelDensity.RIM));
    }

    private static void colourRamp() {
        boolean atStops = true;
        for (int i = 0; i < PixelDensity.STOPS.length; i++)
            atStops &= PixelDensity.colour(PixelDensity.STOPS[i]) == PixelDensity.COLOURS[i];
        expect("each stop takes its own colour", atStops);
        expect("past the ends the ramp is flat", PixelDensity.colour(-40) == PixelDensity.COLOURS[0]
                && PixelDensity.colour(40) == PixelDensity.COLOURS[PixelDensity.COLOURS.length - 1]);
        // Halfway between 0 (#f7f7f7) and +3 (#d6604d): (247+214)/2 = 230.5, (247+96)/2 = 171.5, (247+77)/2 = 162.
        int mid = PixelDensity.colour(1.5);
        expect("between stops the ramp is linear in sRGB, got " + Integer.toHexString(mid),
                mid == ((231 << 16) | (172 << 8) | 162));
    }

    private static void studyRow() {
        PixelDensity.setShown(false);
        expect("the overlay is off by default", !PixelDensity.shown());
        expect("a study view records the overlay", StudyView.get().has("pixelDensity")
                && !StudyView.get().getBoolean("pixelDensity"));

        StudyView.set(new JSONObject().put("pixelDensity", true));
        expect("a row with pixelDensity true shows the map", PixelDensity.shown());
        expect("and leaves the setting alone", !"true".equals(Settings.getProperty("display.showPixelDensity")));
        StudyView.set(new JSONObject().put("pixelDensity", false));
        expect("a row with pixelDensity false hides it", !PixelDensity.shown());

        PixelDensity.setShown(true);
        StudyView.set(new JSONObject().put("camera", new JSONObject()));
        expect("a row without the key keeps the overlay as it was", PixelDensity.shown());
        expect("the menu's switch is written to the settings", "true".equals(Settings.getProperty("display.showPixelDensity")));
        StudyView.set(new JSONObject().put("pixelDensity", false));
        StudyView.clearOverride();
        expect("clearing the override brings back the setting's value", PixelDensity.shown());
        PixelDensity.setShown(false);
        StudyView.clearOverride();
    }

    private static void exportFormat() throws java.io.IOException {
        String state = Files.createTempFile("pixel-density", ".jhv").toString(); // validate wants a readable -state
        expect("-export exr -out is accepted", CommandLine.validate(new String[]{"-export", "exr", "-out", "x.exr", "-state", state}) == null);
        expect("-export still refuses mp4", CommandLine.validate(new String[]{"-export", "mp4", "-out", "x"}) != null);
        CommandLine.setArguments(new String[]{"-export", "exr", "-out", "x.exr"});
        expect("exportFormat reads exr back", "exr".equals(CommandLine.exportFormat()));
        CommandLine.setArguments(new String[]{"-state", state});
        expect("exportFormat is png when the line names none", "png".equals(CommandLine.exportFormat()));
    }
}
