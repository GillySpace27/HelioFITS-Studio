package org.helioviewer.jhv.io;

import java.io.File;
import java.net.URI;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import javax.annotation.Nullable;

import org.helioviewer.jhv.view.uri.FITSImage;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Which image of a multi-image FITS file an API call wants, settled before the layer exists so the
 * loader never opens its "Choose an image" dialog, which nobody drives an API script can answer.
 * The answer travels as image params ("plane" and the file's "planes", so the loader sees the
 * product as already chosen).
 */
public final class PlaneChoice {

    private PlaneChoice() {}

    /**
     * The params that pin {@code image} (a 1-based index or a name) on the file's layer, or null
     * when the file holds a single image. Throws IllegalArgumentException listing the choices when
     * the file holds several and {@code image} is missing or matches none.
     */
    @Nullable
    public static JSONObject imageParams(URI first, @Nullable Object image) {
        List<String> labels = labels(first);
        if (labels.size() < 2)
            return null;
        return new JSONObject().put("plane", resolve(labels, image)).put("planes", new JSONArray(labels));
    }

    /** The 0-based plane for {@code image}; a name matches ignoring case, an index is counted from 1. */
    public static int resolve(List<String> labels, @Nullable Object image) {
        String asked = image == null ? "" : image.toString().trim();
        if (!asked.isEmpty()) {
            for (int i = 0; i < labels.size(); i++)
                if (labels.get(i).equalsIgnoreCase(asked))
                    return i;
            try {
                int n = Integer.parseInt(asked);
                if (n >= 1 && n <= labels.size())
                    return n - 1;
            } catch (NumberFormatException ignored) {
                // a name that matched nothing
            }
        }
        StringBuilder sb = new StringBuilder(asked.isEmpty() ? "this file holds " : "no image '" + asked + "'; this file holds ")
                .append(labels.size()).append(" images, pass image as an index or a name:");
        for (int i = 0; i < labels.size(); i++)
            sb.append(' ').append(i + 1).append(". ").append(labels.get(i)).append(i + 1 < labels.size() ? ";" : "");
        throw new IllegalArgumentException(sb.toString());
    }

    private static final java.util.regex.Pattern FITS = java.util.regex.Pattern.compile("(?i).+\\.(fits|fts|fit)(\\.gz)?$");

    /** The file's image names, read through a FutureTask because the FITS reader throws plain Exception. */
    private static List<String> labels(URI uri) {
        if (!FITS.matcher(uri.getPath() == null ? "" : uri.getPath()).matches())
            return List.of(); // jp2 and the rest hold one image; an unreadable file is the load's to report
        FutureTask<List<String>> read = new FutureTask<>(() ->
                FITSImage.planeNames("file".equalsIgnoreCase(uri.getScheme()) ? new File(uri) : NetFileCache.get(uri).file()));
        read.run();
        try {
            return read.get();
        } catch (ExecutionException e) {
            throw new IllegalArgumentException("could not read " + uri + ": " + e.getCause().getMessage(), e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted reading " + uri, e);
        }
    }
}
