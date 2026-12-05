package org.helioviewer.jhv.io;

import java.net.URI;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.Nonnull;

import org.helioviewer.jhv.app.Commands;
import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.thread.Task;
import org.helioviewer.jhv.time.TimeUtils;

// Lists and loads native FITS files from the PUNCH archive at the Solar Data
// Analysis Center (public, no auth). The archive is a plain directory tree:
// {BASE}/{level}/{product}/{YYYY}/{MM}/{DD}/PUNCH_L{lvl}_{code}_{YYYYMMDDhhmmss}_v{ver}.fits
public final class PunchClient {

    private static final String BASE_URL = "https://umbra.nascom.nasa.gov/punch";
    static final Pattern FILE_PATTERN = Pattern.compile("href=\"(PUNCH_L[0-9A-Z]_[A-Z0-9]{3}_(\\d{14})_v([0-9A-Za-z]+)\\.fits)\"");
    public static final String LATEST_VERSION = "Latest"; // sentinel: newest pipeline version present in the range
    private static final Pattern DIR_PATTERN = Pattern.compile("href=\"([A-Z0-9]{2,4})/\"");
    private static final Pattern NUM_DIR_PATTERN = Pattern.compile("href=\"(\\d{2,4})/\"");
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    public record DataItem(String file, URI uri, long milli, String version) {
        @Override
        public String toString() {
            return TimeUtils.format(milli) + "  " + file;
        }
    }

    /**
     * How a failed archive call gets back to whoever asked. One superinterface rather than the
     * same default on each receiver, so a class implementing several of them does not inherit
     * unrelated copies of the method. The default drops the failure, for callers with nowhere to
     * put it; a dialog overrides it so its labels stop saying they are still working.
     */
    public interface ReceiverFailure {
        String ARCHIVE_UNREACHABLE = "Could not reach the PUNCH archive. Check your connection and try again.";

        default void setPunchResponseFailed(String reason) {}
    }

    public interface ReceiverItems extends ReceiverFailure {
        void setPunchResponseItems(List<DataItem> list);
    }

    public interface ReceiverProducts extends ReceiverFailure {
        void setPunchResponseProducts(List<String> list);
    }

    public interface ReceiverCoverage extends ReceiverFailure {
        // Latest day with data, in UTC epoch ms; 0 if the archive has nothing for this product
        void setPunchResponseCoverage(long latestDayMilli);
    }

    // A modal error on top of the search dialog says nothing the dialog cannot say in its own
    // labels, and it leaves those labels claiming the search is still running.
    private static Task.FailureHandler reportTo(ReceiverFailure receiver) {
        return (logContext, t) -> {
            Log.error(logContext, t);
            receiver.setPunchResponseFailed(ReceiverFailure.ARCHIVE_UNREACHABLE);
        };
    }

    public static void submitSearchTime(@Nonnull ReceiverItems receiver, @Nonnull String level, @Nonnull String product, long start, long end, long cadence, @Nonnull String version) {
        Task.submitBackground("punch", new QueryItems(level, product, start, end, cadence, version), receiver::setPunchResponseItems, reportTo(receiver));
    }

    public static void submitGetProducts(@Nonnull ReceiverProducts receiver, @Nonnull String level) {
        Task.submitBackground("punch", new QueryProducts(level), receiver::setPunchResponseProducts, reportTo(receiver));
    }

    public static void submitGetCoverage(@Nonnull ReceiverCoverage receiver, @Nonnull String level, @Nonnull String product) {
        Task.submitBackground("punch", new QueryCoverage(level, product), receiver::setPunchResponseCoverage, reportTo(receiver));
    }

    /**
     * Resolve a {@link FitsRequest} to the URIs it currently matches. The one entry point the
     * layer needs, so it can re-ask for a new span without knowing anything about this archive's
     * directory layout.
     */
    public static void submitResolve(@Nonnull FitsRequest request, @Nonnull java.util.function.Consumer<List<URI>> receiver) {
        Task.submitBackground("punch", new QueryItems(request.level(), request.product(), request.startTime(),
                        request.endTime(), request.cadence(), request.version()),
                items -> receiver.accept(items.stream().map(DataItem::uri).toList()),
                "Error listing the PUNCH archive");
    }

    public static void submitLoad(@Nonnull List<DataItem> items, @Nonnull String level, @Nonnull String product, long start, long end, long cadence, @Nonnull String version) {
        submitLoad(items, level, product, start, end, cadence, version, layer -> {});
    }

    /** As above, and {@code onLayer} sees the layer once it exists (PunchLatest sets the filter there). */
    public static void submitLoad(@Nonnull List<DataItem> items, @Nonnull String level, @Nonnull String product, long start, long end, long cadence, @Nonnull String version,
                                  @Nonnull java.util.function.Consumer<ImageLayer> onLayer) {
        submitLoad(items, level, product, start, end, cadence, version, onLayer, null);
    }

    /** As above, with image params that pin which image of a multi-image file the layer shows (see PlaneChoice). */
    public static void submitLoad(@Nonnull List<DataItem> items, @Nonnull String level, @Nonnull String product, long start, long end, long cadence, @Nonnull String version,
                                  @Nonnull java.util.function.Consumer<ImageLayer> onLayer, @javax.annotation.Nullable org.json.JSONObject imageParams) {
        List<URI> uris = items.stream().map(DataItem::uri).toList();
        Commands.loadImage(uris, imageParams).thenAccept(layer -> {
            if (layer != null) {
                onLayer.accept(layer);
                rememberQuery(layer, level, product, start, end, cadence, version, uris);
                // The layer keeps the query too, not just this side map: the side map is weak,
                // private to the missing-frames action, and never serialized, so it could not make
                // the layer follow the master time range or survive a restore.
                layer.setFitsRequest(new FitsRequest(FitsRequest.Archive.PUNCH, level, product, version, cadence, start, end));
                // Raw PUNCH FITS carry no display range, so each frame would auto-normalize to its
                // own percentile range and the movie strobes. The layer loads immediately; in the
                // background PunchRange samples a bounded subset, derives one shared range, and pins
                // the whole layer to it (ImageLayer.setFixedRange) so every frame decodes
                // identically: the strobe disappears once the range arrives, without blocking the load.
                Task.submitBackground("punch-range", () -> PunchRange.compute(uris), range -> {
                    if (range != null)
                        layer.setFixedRange(range[0], range[1]);
                }, "Error computing the PUNCH display range");
            }
        });
    }

    // ---- per-layer query state, for the "check missing frames" refresh action -----

    public record RefreshResult(int existingCount, int newCount, ImageLayer newLayer) {}

    public interface RefreshReceiver {
        void onRefreshComplete(RefreshResult result);
    }

    private record QueryState(String level, String product, long start, long end, long cadence, String version, Set<URI> loadedUris) {}

    // Weak so we do not pin layers that the user has removed
    private static final Map<ImageLayer, QueryState> layerQueries = Collections.synchronizedMap(new WeakHashMap<>());

    static void rememberQuery(ImageLayer layer, String level, String product, long start, long end, long cadence, String version, List<URI> uris) {
        layerQueries.put(layer, new QueryState(level, product, start, end, cadence, version, new HashSet<>(uris)));
    }

    public static boolean hasRememberedQuery(ImageLayer layer) {
        return layerQueries.containsKey(layer);
    }

    // Re-runs the original query, diffs against the URIs we already loaded for this layer,
    // and loads any new ones as a fresh layer (so the user can compare or replace)
    public static void submitRefresh(@Nonnull ImageLayer layer, @Nonnull RefreshReceiver receiver) {
        QueryState q = layerQueries.get(layer);
        if (q == null) {
            receiver.onRefreshComplete(new RefreshResult(0, 0, null));
            return;
        }
        Task.submitBackground("punch-refresh", new QueryItems(q.level, q.product, q.start, q.end, q.cadence, q.version), items -> {
            List<URI> newUris = new ArrayList<>();
            for (DataItem it : items)
                if (!q.loadedUris.contains(it.uri))
                    newUris.add(it.uri);
            if (newUris.isEmpty()) {
                receiver.onRefreshComplete(new RefreshResult(q.loadedUris.size(), 0, null));
                return;
            }
            Commands.loadImage(newUris).thenAccept(newLayer -> {
                // Track the union on the original layer so a second refresh diffs correctly
                q.loadedUris.addAll(newUris);
                if (newLayer != null)
                    rememberQuery(newLayer, q.level, q.product, q.start, q.end, q.cadence, q.version, newUris);
                receiver.onRefreshComplete(new RefreshResult(q.loadedUris.size() - newUris.size(), newUris.size(), newLayer));
            });
        }, "Error refreshing PUNCH layer");
    }

    private static String readIndex(String url) throws Exception {
        try (NetClient nc = NetClient.of(new URI(url), true, NetClient.NetCache.NETWORK)) {
            boolean ok = nc.isSuccessful();
            String body = ok ? nc.getSource().readUtf8() : null;
            // Log.info("PUNCH " + url + " -> " + (ok ? body.length() + " bytes" : "not ok"));
            if (!ok)
                Log.info("PUNCH " + url + " -> not ok");

            return body;
        }
    }

    private record QueryProducts(String level) implements Callable<List<String>> {
        @Override
        public List<String> call() throws Exception {
            String html = readIndex(BASE_URL + '/' + level + '/');
            List<String> products = new ArrayList<>();
            if (html != null) {
                Matcher m = DIR_PATTERN.matcher(html);
                while (m.find())
                    products.add(m.group(1));
            }
            return products;
        }
    }

    private record QueryCoverage(String level, String product) implements Callable<Long> {
        @Override
        public Long call() throws Exception {
            // Walk year -> month -> day, picking the lexicographically largest at each level
            String latestYear = latestNumeric(BASE_URL + '/' + level + '/' + product + '/');
            if (latestYear == null)
                return 0L;
            String latestMonth = latestNumeric(BASE_URL + '/' + level + '/' + product + '/' + latestYear + '/');
            if (latestMonth == null)
                return 0L;
            String latestDay = latestNumeric(BASE_URL + '/' + level + '/' + product + '/' + latestYear + '/' + latestMonth + '/');
            if (latestDay == null)
                return 0L;
            return TimeUtils.parseDate(latestYear + "-" + latestMonth + "-" + latestDay);
        }

        private static String latestNumeric(String url) throws Exception {
            String html = readIndex(url);
            if (html == null)
                return null;
            String latest = null;
            Matcher m = NUM_DIR_PATTERN.matcher(html);
            while (m.find()) {
                String s = m.group(1);
                if (latest == null || s.compareTo(latest) > 0)
                    latest = s;
            }
            return latest;
        }
    }

    private record QueryItems(String level, String product, long start, long end, long cadence, String version) implements Callable<List<DataItem>> {
        @Override
        public List<DataItem> call() throws Exception {
            List<DataItem> all = new ArrayList<>();
            for (long day = TimeUtils.floorDay(start); day <= end; day += TimeUtils.DAY_IN_MILLIS)
                listDay(all, day);

            // Pick a single pipeline version so a movie is never a mix of, e.g., v0k and v0l (their
            // calibrations differ; mixing strobes). "Latest" = the newest version present in the
            // range; otherwise the exact version requested. Frames lacking that version are dropped
            // (gaps are preferable to mixing). Version strings are short and same-length (v0k < v0l),
            // so natural ordering gives the newest.
            String target = targetVersion(all, version);

            // Keep the chosen version, newest-per-timestamp (each timestamp+version is unique here).
            TreeMap<Long, DataItem> found = new TreeMap<>();
            for (DataItem item : all)
                if (target == null || target.equals(item.version()))
                    found.put(item.milli(), item);

            // listDay already dropped anything outside [start, end], so the first kept item seeds
            // the cadence check and every later one is measured against the last one kept.
            List<DataItem> result = new ArrayList<>(found.size());
            for (DataItem item : found.values()) {
                if (result.isEmpty() || item.milli() - result.getLast().milli() >= cadence) {
                    result.add(item);
                }
            }
            return result;
        }

        private void listDay(List<DataItem> all, long day) throws Exception {
            LocalDateTime date = LocalDateTime.ofEpochSecond(day / 1000, 0, ZoneOffset.UTC);
            String dirUrl = String.format("%s/%s/%s/%04d/%02d/%02d/", BASE_URL, level, product, date.getYear(), date.getMonthValue(), date.getDayOfMonth());
            String html = readIndex(dirUrl);
            if (html == null)
                return;

            int matched = 0;
            Matcher m = FILE_PATTERN.matcher(html);
            while (m.find()) {
                String file = m.group(1);
                long milli = TimeUtils.parse(FILE_TIME, m.group(2));
                if (milli >= start && milli <= end)
                    all.add(new DataItem(file, URI.create(dirUrl + file), milli, m.group(3)));
                matched++;
            }
            Log.info("PUNCH parsed " + matched + " files from " + dirUrl);
        }
    }

    /**
     * The one version a query keeps: the newest present for "Latest" (v0m over v0l), else the one asked for.
     * The dialog offers "v0m" while a file name parses to "0m", so a leading "v" is dropped; comparing them
     * as they were found 0 frames for every version picked by name.
     */
    static String targetVersion(List<DataItem> all, String version) {
        if (version == null || version.isBlank() || LATEST_VERSION.equals(version))
            return all.stream().map(DataItem::version).max(Comparator.naturalOrder()).orElse(null);
        String v = version.trim();
        return v.length() > 1 && (v.charAt(0) == 'v' || v.charAt(0) == 'V') ? v.substring(1) : v;
    }

    private PunchClient() {}
}
