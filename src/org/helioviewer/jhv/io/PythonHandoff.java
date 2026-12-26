package org.helioviewer.jhv.io;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.annotation.Nullable;

import org.helioviewer.jhv.gui.dialog.ImageDialog;
import org.helioviewer.jhv.image.ImageBuffer;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Send to Python, the part a person reads: what to load instead when a layer has no FITS files, and
 * how the exported files differ from the picture when Studio shows a layer with a background taken off.
 *
 * <p>The exported frames themselves are {@link FitsExport}'s and are never changed here. For a LASCO
 * layer shown without its background, the background of each frame goes beside them as a file of its
 * own ({@link BackgroundFiles}, DN per second), and the manifest and the snippet say how Studio takes
 * it off: values / EXPTIME - background, which is FITSImage.lascoPerSecond on the exported values.
 */
public final class PythonHandoff {

    /** The folder, inside the export, that holds the backgrounds. */
    static final String BACKGROUNDS = "backgrounds";

    /** The manual page about all of this, as the manual's contents list names it. */
    public static final String PAGE = "From Studio to Python";

    /**
     * What the layer's picture has taken off that the exported files do not.
     *
     * @param lasco the choice behind a LASCO layer's background, or null when none is taken off
     * @param own   the user's own background on any other layer, by file name, or null
     */
    public record Shown(@Nullable LascoBackground.Choice lasco, @Nullable String own) {

        public static final Shown AS_SERVED = new Shown(null, null);

        /** Read from the layer's settings and the frame on screen. On the event thread. */
        public static Shown of(ImageLayer layer) {
            ImageProcessingSettings.FITSParameters p = layer.getProcessingSettings().fitsParameters();
            View.ImageData data = layer.getImageData();
            if (!p.subtractBackground() || data == null)
                return AS_SERVED;
            ImageBuffer buffer = data.imageBuffer();
            if (buffer.background() != null)
                return new Shown(p.background(), null);
            return buffer.isBackgroundSubtracted() ? new Shown(null, FrameBackground.describe(p.background())) : AS_SERVED;
        }
    }

    /** Why a layer cannot be sent, and what to load instead. {@code streamed}: a Helioviewer layer, which has the FITS button. */
    public static String refusal(boolean streamed, Collection<URI> uris) {
        String sources = "New Layer has the FITS sources: " + ImageDialog.TAB_VSO + " for AIA, HMI, EIT, LASCO and more, "
                + ImageDialog.TAB_DIRECT + " for PUNCH, Solar Orbiter, ASPIICS, MLSO and LASCO C2 and C3, and "
                + ImageDialog.TAB_LIBRARY + " for files already on this computer.";
        String again = "\n\nThen select the new layer and choose Send to Python again.";
        if (streamed)
            return "This layer came from " + ImageDialog.TAB_HV + ": 8-bit browse pictures, not the measured values, so there is no FITS file to send."
                    + "\n\nTo get the same frames as FITS, press the FITS button in this layer's options (Use FITS). It opens them as a new layer."
                    + "\n\nOr load the data again from a FITS source. " + sources + again;
        if (uris.stream().anyMatch(u -> String.valueOf(u.getPath()).toLowerCase(Locale.ROOT).matches(".*\\.(jp2|jpx|j2k)$")))
            return "This layer's files are JPEG 2000 pictures, not the measured values, so there is no FITS file to send."
                    + "\n\nLoad the same data as FITS instead. " + sources + again;
        return "None of this layer's FITS files is on this computer yet, or the layer was not loaded from FITS."
                + "\n\nIf it is still loading, try again when it has finished. Otherwise load the data as FITS. " + sources + again;
    }

    /**
     * Records in the manifest what the picture has taken off, and for a LASCO layer writes the
     * background of each frame under backgrounds/. {@code sources} are the export's source files. A
     * background that cannot be had is a warning in the manifest; the exported frames are not touched.
     */
    public static void describe(Path outDir, JSONObject manifest, List<File> sources, Shown shown) throws IOException {
        if (shown.lasco() == null && shown.own() == null)
            return;
        JSONArray warnings = manifest.getJSONArray("warnings");
        if (shown.own() != null) {
            manifest.put("shown_minus", shown.own());
            warnings.put("Studio shows this layer with a background taken off (" + shown.own() + "); these files still have it");
        } else {
            Map<String, File> byName = new HashMap<>();
            for (File source : sources)
                byName.put(FitsExport.outputName(source), source);
            for (Object o : manifest.getJSONArray("files")) {
                JSONObject entry = (JSONObject) o;
                String name = entry.getString("file");
                if (!entry.has("exptime")) { // Studio leaves such a frame as served (FITSImage.subtractBackground)
                    warnings.put(name + ": no exposure time in the header, so Studio takes no background off it either");
                    continue;
                }
                BackgroundFiles.Written written;
                try {
                    written = BackgroundFiles.write(List.of(byName.get(name)), shown.lasco(), outDir.resolve(BACKGROUNDS).toFile());
                } catch (IOException e) { // the export is never lost for want of a background
                    written = new BackgroundFiles.Written(List.of(), List.of(String.valueOf(e.getMessage())));
                }
                if (written.files().isEmpty())
                    warnings.put(name + ": no background file written (" + String.join("; ", written.skipped()) + ")");
                else
                    entry.put("background", BACKGROUNDS + "/" + written.files().getFirst().getName());
            }
            if (backgrounds(manifest) > 0)
                manifest.put("backgrounds", "What Studio takes off each frame before drawing it, in DN per second. The picture's values are"
                        + " file / exptime - background; the files themselves still have the background, in DN.");
        }
        Files.writeString(outDir.resolve("manifest.json"), manifest.toString(2), StandardCharsets.UTF_8);
    }

    /** How many of the manifest's frames have a background file. */
    static int backgrounds(JSONObject manifest) {
        int n = 0;
        for (Object o : manifest.getJSONArray("files"))
            if (((JSONObject) o).has("background"))
                n++;
        return n;
    }

    /** What the person is told when the export is done; {@code samp} is the line about SAMP. */
    public static String done(Path outDir, JSONObject manifest, String samp) {
        int n = manifest.getJSONArray("files").length();
        int backgrounds = backgrounds(manifest);
        String differs = "";
        if (backgrounds > 0)
            differs = "\n\nThese files will not look like the picture: Studio shows LASCO with its background removed, and the files still have it."
                    + " The background of " + (backgrounds == n ? "each frame" : backgrounds + " of the " + n + " frames")
                    + " is in the " + BACKGROUNDS + " folder, and the code uses it to make what Studio draws, under the name shown.";
        else if (manifest.has("shown_minus"))
            differs = "\n\nThese files will not look like the picture: Studio shows this layer with a background removed ("
                    + manifest.getString("shown_minus") + "), and the files still have it.";
        return n + " file(s) written to " + outDir
                + "\n\nPython code that opens " + (n == 1 ? "it" : "all of them, in time order,") + " with sunpy is on the clipboard: paste it into a script or notebook."
                + differs
                + "\n\nmanifest.json there says exactly what was and was not applied, and hfrecord.json is the processing record"
                + " (each file's HISTORY cards carry its steps). The user manual's page \"" + PAGE + "\" goes on from here.\n" + samp;
    }

    private PythonHandoff() {}
}
