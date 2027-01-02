package org.helioviewer.jhv.gui.registry;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import javax.annotation.Nullable;
import javax.swing.Timer;

import org.helioviewer.jhv.app.Commands;
import org.helioviewer.jhv.app.state.ViewState;
import org.helioviewer.jhv.automation.Automation;
import org.helioviewer.jhv.automation.Track;
import org.helioviewer.jhv.display.Display;
import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.display.MapMode;
import org.helioviewer.jhv.image.FilterChain;
import org.helioviewer.jhv.image.ImageFilter;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.io.APIRequest;
import org.helioviewer.jhv.io.BackgroundMethod;
import org.helioviewer.jhv.io.Directories;
import org.helioviewer.jhv.io.FitsLibraryDatasetLoad;
import org.helioviewer.jhv.io.LascoBackground;
import org.helioviewer.jhv.io.MovieBackground;
import org.helioviewer.jhv.io.PlaneChoice;
import org.helioviewer.jhv.io.PunchClient;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layers;
import org.helioviewer.jhv.layers.filters.BackgroundPanel;
import org.helioviewer.jhv.movie.ExportMovie;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.movie.ProcessingRecord;
import org.helioviewer.jhv.thread.Task;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.time.TimeUtils;
import org.helioviewer.jhv.timelines.AutomationTimelineLayer;
import org.helioviewer.jhv.view.View;
import org.helioviewer.jhv.view.uri.DecodeDump;

import org.json.JSONArray;
import org.json.JSONObject;

import static org.helioviewer.jhv.gui.registry.CommandRegistry.object;
import static org.helioviewer.jhv.gui.registry.CommandSpec.Effect;

/**
 * The data commands: what a notebook, the heliofits Python client or the MCP server needs to do
 * a task rather than press a menu item. Load a dataset as a layer and wait for its frames, list,
 * reload and remove layers, set a filter, set and read the view, write one frame's decoded values
 * as an hf-decode-dump/1 document, and render, export a still or export a movie at a given size.
 *
 * <p>Ids are camelCase like the rest of the registry and are API: never renamed. Argument names
 * are snake_case, as the Python side spells them. Each command is one add() here; docs/commands.json
 * carries the same schemas to every front end, and the heliofits package copies that file.
 *
 * <p>A layer is named by a small integer, {@code layer_id}, given when it is first seen by one of
 * these commands and kept until the layer is removed; it is not stable across runs of Studio.
 *
 * <p>Loads and exports answer when they are done, through {@link Dispatch.Deferred}: the handler
 * starts the work on the event thread and a timer or completion fulfils the promise later.
 */
final class DataCommands {

    private static final String TIME_DESC = "UTC time, ISO 8601 (2024-05-10T12:00 or 2024-05-10T12:00:00.000)";
    private static final int POLL_MS = 250;

    private static final Map<ImageLayer, Integer> ids = new WeakHashMap<>();
    private static final AtomicInteger nextId = new AtomicInteger(1);

    private DataCommands() {}

    static void register() {
        CommandRegistry.add(new CommandSpec("layerAdd",
                "Add an image layer for a dataset over a time range and wait for its frames", Effect.WRITE,
                object("{\"source\":{\"type\":\"string\",\"enum\":[\"jp2\",\"fits-library\"],"
                        + "\"description\":\"jp2: Helioviewer pictures over JPIP; fits-library: the HelioFITS Core cache on this computer\"},"
                        + "\"dataset\":{\"type\":\"string\",\"description\":\"jp2: the dataset as the server lists it, e.g. 'AIA 193' (with observatory); fits-library: a Core dataset key or uid\"},"
                        + "\"observatory\":{\"type\":\"string\",\"description\":\"jp2 only: the observatory, e.g. 'SDO'\"},"
                        + "\"start\":{\"type\":\"string\",\"description\":\"" + TIME_DESC + "\"},"
                        + "\"end\":{\"type\":\"string\",\"description\":\"" + TIME_DESC + "\"},"
                        + "\"cadence_s\":{\"type\":\"integer\",\"minimum\":1,\"description\":\"jp2 only: wanted spacing in seconds; omit for the server's default\"},"
                        + "\"image\":{\"description\":\"Which image of a multi-image FITS file to show (PUNCH PTM and CTM hold three): a 1-based index or a name such as Polar_tB. Required when the file holds several; the error lists them\"},"
                        + "\"wait\":{\"type\":\"string\",\"enum\":[\"all\",\"first\",\"none\"],"
                        + "\"description\":\"Answer when every frame is loaded (default), when the first is shown, or at once\"}}",
                        "source", "dataset", "start", "end"),
                out("{\"layer_id\":{\"type\":\"integer\"},\"frames\":{\"type\":\"integer\"},\"name\":{\"type\":\"string\"},\"loading\":{\"type\":\"boolean\"}}"),
                DataCommands::layerAdd, () -> true));
        CommandRegistry.add(new CommandSpec("layerAddPunch",
                "Add a PUNCH layer from the public archive, as New PUNCH Layer does: one product and pipeline version over a time range, with one shared display range",
                Effect.WRITE,
                object("{\"level\":{\"type\":\"string\",\"enum\":[\"1\",\"2\",\"3\",\"Q\"],\"description\":\"Data level; 3 for the science mosaics (PAM, CAM, PTM, CTM)\"},"
                        + "\"product\":{\"type\":\"string\",\"description\":\"The product code as the archive lists it, e.g. PAM, CAM, PTM, CTM\"},"
                        + "\"start\":{\"type\":\"string\",\"description\":\"" + TIME_DESC + "\"},"
                        + "\"end\":{\"type\":\"string\",\"description\":\"" + TIME_DESC + "\"},"
                        + "\"version\":{\"type\":\"string\",\"description\":\"Pipeline version, e.g. v0m; omit or 'latest' for the newest present in the range (never a mix)\"},"
                        + "\"cadence_s\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"Wanted spacing in seconds; omit or 0 for every frame\"},"
                        + "\"image\":{\"description\":\"Which image of a multi-image FITS file to show (PUNCH PTM and CTM hold three): a 1-based index or a name such as Polar_tB. Required when the file holds several; the error lists them\"},"
                        + "\"wait\":{\"type\":\"string\",\"enum\":[\"all\",\"first\",\"none\"],\"description\":\"As layerAdd\"}}",
                        "level", "product", "start", "end"),
                out("{\"layer_id\":{\"type\":\"integer\"},\"frames\":{\"type\":\"integer\"},\"name\":{\"type\":\"string\"},\"loading\":{\"type\":\"boolean\"}}"),
                DataCommands::layerAddPunch, () -> true));
        CommandRegistry.add(new CommandSpec("layerOpenFiles",
                "Open image files on this computer as one layer, as Open Image Layer does: FITS, JPEG 2000 or images, named one by one or by folder",
                Effect.WRITE,
                object("{\"paths\":{\"type\":\"array\",\"minItems\":1,\"items\":{\"type\":\"string\"},"
                        + "\"description\":\"Files, or folders whose FITS and JPEG 2000 files (not subfolders) are all opened, in name order\"},"
                        + "\"image\":{\"description\":\"Which image of a multi-image FITS file to show (PUNCH PTM and CTM hold three): a 1-based index or a name such as Polar_tB. Required when the file holds several; the error lists them\"},"
                        + "\"wait\":{\"type\":\"string\",\"enum\":[\"all\",\"first\",\"none\"],\"description\":\"As layerAdd\"}}", "paths"),
                out("{\"layer_id\":{\"type\":\"integer\"},\"frames\":{\"type\":\"integer\"},\"name\":{\"type\":\"string\"},\"loading\":{\"type\":\"boolean\"}}"),
                DataCommands::layerOpenFiles, () -> true));
        CommandRegistry.add(new CommandSpec("layerList", "The image layers in the scene, with their ids", Effect.READ,
                CommandRegistry.object("{}"),
                out("{\"layers\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}}}"),
                args -> {
                    JSONArray list = new JSONArray();
                    for (ImageLayer layer : Layers.getImageLayers())
                        list.put(describe(layer));
                    return new JSONObject().put("layers", list);
                }, () -> true));
        CommandRegistry.add(new CommandSpec("layerRemove", "Remove an image layer from the scene", Effect.DESTRUCTIVE,
                object("{\"layer_id\":{\"type\":\"integer\",\"description\":\"From layerAdd or layerList\"}}", "layer_id"),
                CommandRegistry.object("{}"), args -> {
                    Layers.remove(layer(args));
                    return new JSONObject();
                }, () -> true));
        CommandRegistry.add(new CommandSpec("layerMaster",
                "Make an image layer the master (active) one, as its radio in the sidebar does: the movie and its export step by the master's frames", Effect.WRITE,
                object("{\"layer_id\":{\"type\":\"integer\",\"description\":\"From layerAdd or layerList\"}}", "layer_id"),
                out("{\"layer\":{\"type\":\"object\",\"description\":\"The layer as layerList shows it\"}}"), args -> {
                    ImageLayer layer = layer(args), before = Layers.getActiveImageLayer();
                    Layers.setActiveImageLayer(layer);
                    Layers.fireLayerUpdated(before); // both rows' radios repaint
                    Layers.fireLayerUpdated(layer);
                    return new JSONObject().put("layer", describe(layer));
                }, () -> true));
        CommandRegistry.add(new CommandSpec("layerReload",
                "Read a layer's frames again; a FITS library layer queries the cache afresh, so files added since are picked up", Effect.WRITE,
                object("{\"layer_id\":{\"type\":\"integer\",\"description\":\"From layerAdd or layerList\"},"
                        + "\"wait\":{\"type\":\"string\",\"enum\":[\"all\",\"first\",\"none\"],\"description\":\"As layerAdd\"}}", "layer_id"),
                out("{\"layer_id\":{\"type\":\"integer\"},\"frames\":{\"type\":\"integer\"},\"name\":{\"type\":\"string\"},\"loading\":{\"type\":\"boolean\"}}"),
                DataCommands::layerReload, () -> true));
        CommandRegistry.add(new CommandSpec("filterSet", "Set a layer's image filter (optionally chained with more filters, each with a strength) and its FITS display parameters", Effect.WRITE,
                object("{\"layer_id\":{\"type\":\"integer\",\"description\":\"From layerAdd or layerList\"},"
                        + "\"filter\":{\"type\":\"string\",\"enum\":[\"none\",\"mgn\",\"wow\",\"rhef\"],\"description\":\"The filter; with chain, the first of them, at full strength\"},"
                        + "\"chain\":{\"type\":\"array\",\"maxItems\":3,\"description\":\"Filters applied after filter, in series, replacing any chain the layer has; [] clears it. "
                        + "Each stage mixes its output with its input: (1 - strength) * input + strength * filtered. At most 3 filters in all, filter included "
                        + "(the jhv.filterChain.maxStages setting, 2 to 4). Ignored when filter is none.\","
                        + "\"items\":{\"type\":\"object\",\"properties\":{\"filter\":{\"type\":\"string\",\"enum\":[\"mgn\",\"wow\",\"rhef\"]},"
                        + "\"strength\":{\"type\":\"number\",\"minimum\":0,\"maximum\":1,\"description\":\"Default 1\"}},\"required\":[\"filter\"],\"additionalProperties\":false}},"
                        + "\"params\":{\"type\":\"object\",\"description\":\"The layer's image parameters by the names a saved session uses: "
                        + "clippingMode, clippingMin, clippingMax, scalingMode, gamma, beta, alpha, plane, subtractBackground, pixelSampling (BlockMean or Nearest), blockFactor (0 for Auto, or 1, 2, 4, 8, 16), pixelFootprint (true or false; the footprint filter, under BlockMean), and the display settings\"}}",
                        "layer_id"),
                CommandRegistry.object("{}"), args -> {
                    // Read before the layer is looked up, so a bad chain is refused on its own account.
                    FilterChain chain = args.has("chain") ? chain(args.getJSONArray("chain")) : null;
                    ImageFilter.Type first = args.has("filter") ? filter(args.getString("filter")) : null;
                    ImageLayer layer = layer(args);
                    if (first != null || chain != null)
                        layer.setFilter(first != null ? first : layer.getFilter(), chain != null ? chain : layer.getFilterChain());
                    if (args.has("params"))
                        layer.applyImageParams(args.getJSONObject("params"));
                    Layers.fireLayerUpdated(layer);
                    return new JSONObject();
                }, () -> true));
        CommandRegistry.add(new CommandSpec("viewSet", "Set the view: projection, zoom, Box-Cox lambda, tracking, corona", Effect.WRITE,
                object("{\"projection\":{\"type\":\"string\",\"enum\":[\"orthographic\",\"hpc\",\"helioradial\",\"helioradialUnrolled\",\"latitudinal\"]},"
                        + "\"zoom\":{\"type\":\"number\",\"exclusiveMinimum\":0,\"description\":\"Zoom by this factor, above 1 closer\"},"
                        + "\"warp_lambda\":{\"type\":\"number\",\"minimum\":-1,\"maximum\":1,\"description\":\"Box-Cox radial lambda of the helioradial projections\"},"
                        + "\"tracking\":{\"type\":\"boolean\"},\"show_corona\":{\"type\":\"boolean\"},\"differential_rotation\":{\"type\":\"boolean\"},"
                        + "\"multiview\":{\"type\":\"boolean\"},"
                        + "\"render_3d\":{\"type\":\"boolean\",\"description\":\"The Projection palette's Render in 3D (T on the canvas); it shows in Helioradial\"},"
                        + "\"jhv_scale\":{\"type\":\"boolean\",\"description\":\"The Projection palette's JHelioviewer scale: the helioradial projections draw the disk at 1 over the field radius and run to the corner of the widest layer. With a wide field such as PUNCH the solar disk becomes very small\"},"
                        + "\"auto_refresh\":{\"type\":\"boolean\",\"description\":\"The toolbar's Refresh: keep the layers' newest data coming in\"},"
                        + "\"crop_rsun\":{\"anyOf\":[{\"type\":\"number\",\"exclusiveMinimum\":1},{\"type\":\"string\",\"enum\":[\"auto\"]}],"
                        + "\"description\":\"The Projection palette's Crop: the outer radius in solar radii where the helioradial projections stop, above 1, or auto for the whole loaded field\"},"
                        + "\"disk_scale\":{\"type\":\"number\",\"minimum\":" + Display.DISK_SCALE_MIN + ",\"maximum\":" + Display.DISK_SCALE_MAX + ",\"description\":\"The Projection palette's Disk: how large the solar disk is drawn in the helioradial projections\"},"
                        + "\"surface_model\":{\"type\":\"string\",\"enum\":[\"PlaneOfSky\",\"CelestialSphere\",\"ThomsonSphere\"],\"description\":\"The Projection palette's Surface: where wide-field brightness is placed in depth\"},"
                        + "\"surface_from_image\":{\"type\":\"boolean\",\"description\":\"In the composed sky, measure the surface from the observer who took each image rather than from the viewpoint\"},"
                        + "\"each_observer\":{\"type\":\"boolean\",\"description\":\"The Projection palette's Each image at its observer, in Helioradial with Render in 3D\"},"
                        + "\"observer_sky\":{\"type\":\"boolean\",\"description\":\"The Projection palette's Project onto the sky: the projection in force, drawn on the observer's sky\"}}"),
                CommandRegistry.object("{}"), args -> {
                    Double crop = args.has("crop_rsun") ? cropRsun(args.get("crop_rsun")) : null; // refused before anything changes
                    org.helioviewer.jhv.display.SurfaceModel surface = args.has("surface_model") ? org.helioviewer.jhv.display.SurfaceModel.valueOf(args.getString("surface_model")) : null;
                    if (surface == org.helioviewer.jhv.display.SurfaceModel.ThomsonSphere && !org.helioviewer.jhv.layers.ViewpointLayerOptions.allowsThomsonSphere())
                        throw new IllegalArgumentException("the Thomson sphere needs a viewpoint that is not a location");
                    if (args.has("projection"))
                        ViewState.setProjection(projection(args.getString("projection")));
                    if (args.has("warp_lambda"))
                        ViewState.setWarpLambda(args.getDouble("warp_lambda"));
                    if (crop != null) { // as the Crop slider: take the crop back from CME tracking first
                        if (org.helioviewer.jhv.display.CMETracker.getMode() == org.helioviewer.jhv.display.CMETracker.Mode.CROP)
                            org.helioviewer.jhv.display.CMETracker.stop();
                        Display.setWarpOuterRadius(crop);
                        DisplayController.display();
                    }
                    if (args.has("disk_scale"))
                        Display.setDiskScale(args.getDouble("disk_scale"));
                    if (surface != null)
                        Display.setSurfaceModel(surface);
                    if (args.has("surface_from_image"))
                        Display.setSurfaceFromImage(args.getBoolean("surface_from_image"));
                    if (args.has("each_observer"))
                        Display.setHelioradialPerObserver(args.getBoolean("each_observer"));
                    if (args.has("observer_sky"))
                        org.helioviewer.jhv.gui.SettingCommands.set("toggleObserverSky", args.getBoolean("observer_sky"));
                    if (args.has("disk_scale") || surface != null || args.has("surface_from_image") || args.has("each_observer"))
                        DisplayController.display();
                    if (args.has("tracking"))
                        ViewState.setTracking(args.getBoolean("tracking"));
                    if (args.has("show_corona"))
                        ViewState.setShowCorona(args.getBoolean("show_corona"));
                    if (args.has("differential_rotation"))
                        ViewState.setDifferentialRotation(args.getBoolean("differential_rotation"));
                    if (args.has("multiview"))
                        ViewState.setMultiview(args.getBoolean("multiview"));
                    if (args.has("render_3d") && args.getBoolean("render_3d") != Display.isHelioradial3D())
                        Commands.toggleRender3D();
                    if (args.has("jhv_scale"))
                        Display.setJhvScale(args.getBoolean("jhv_scale"));
                    if (args.has("auto_refresh"))
                        ViewState.setRefresh(args.getBoolean("auto_refresh"));
                    if (args.has("zoom")) {
                        double zoom = args.getDouble("zoom");
                        if (!(zoom > 0))
                            throw new IllegalArgumentException("zoom must be above 0");
                        DisplayController.zoomBy(zoom);
                    }
                    return new JSONObject();
                }, () -> true));
        CommandRegistry.add(new CommandSpec("animate",
                "Make settings change with the movie's time, as a slider's Animate does: each track moves one setting through keys, on screen and in an export alike", Effect.WRITE,
                object("{\"tracks\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"Replaces every track; [] clears them, and leaving it out only reads them. "
                        + "Each: param, and keys, a list of {time (UTC), value, interp (linear by default, smooth or hold: how it reaches the next key)}; the first and last values hold beyond the keys. "
                        + "param is display.warpOuterRadius (the Crop, solar radii), display.warpLambda, display.diskScale, hdr.gain, hdr.knee, hdr.inRange or pizza.turn, "
                        + "or with layer_id one of opacity, blend, sharpen, enhanced, upsilonLow, upsilonHigh, brightOffset, brightScale. "
                        + "A crop being animated and cmeTrack in crop mode fight over it: use one\"}}"),
                out("{\"tracks\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}}}"),
                DataCommands::animate, () -> true));
        CommandRegistry.add(new CommandSpec("viewGet", "The current view", Effect.READ, CommandRegistry.object("{}"),
                out("{\"projection\":{\"type\":\"string\"},\"warp_lambda\":{\"type\":\"number\"},\"zoom\":{\"type\":\"number\"},"
                        + "\"tracking\":{\"type\":\"boolean\"},\"show_corona\":{\"type\":\"boolean\"},\"differential_rotation\":{\"type\":\"boolean\"},"
                        + "\"multiview\":{\"type\":\"boolean\"},\"surface_model\":{\"type\":\"string\"},\"annotation_mode\":{\"type\":\"string\"},"
                        + "\"render_3d\":{\"type\":\"boolean\"},\"jhv_scale\":{\"type\":\"boolean\"},\"auto_refresh\":{\"type\":\"boolean\"},"
                        + "\"crop_rsun\":{\"description\":\"The Crop's outer radius in solar radii, or auto\"},\"disk_scale\":{\"type\":\"number\"},"
                        + "\"surface_from_image\":{\"type\":\"boolean\"},\"each_observer\":{\"type\":\"boolean\"},\"observer_sky\":{\"type\":\"boolean\"}}"),
                args -> {
                    ViewState.ModeData mode = ViewState.modeData();
                    return new JSONObject()
                            .put("projection", lower(mode.projection().name()))
                            .put("warp_lambda", mode.warpLambda())
                            .put("zoom", Display.getActiveViewport().zoom)
                            .put("tracking", mode.tracking())
                            .put("show_corona", mode.showCorona())
                            .put("differential_rotation", mode.differentialRotation())
                            .put("multiview", mode.multiview())
                            .put("surface_model", mode.surfaceModel().name())
                            .put("annotation_mode", mode.annotationMode().name())
                            .put("render_3d", Display.isHelioradial3D())
                            .put("jhv_scale", Display.isJhvScale())
                            .put("auto_refresh", ViewState.isRefresh())
                            .put("crop_rsun", Display.getWarpOuterRadius() > 0 ? (Object) Display.getWarpOuterRadius() : "auto")
                            .put("disk_scale", Display.getDiskScale())
                            .put("surface_from_image", Display.isSurfaceFromImage())
                            .put("each_observer", Display.isHelioradialPerObserver())
                            .put("observer_sky", mode.projection() == org.helioviewer.jhv.display.MapMode.ObserverSky);
                }, () -> true));
        CommandRegistry.add(new CommandSpec("frameGet",
                "Write one FITS frame's decoded values, as the layer shows them before any colour table, to an hf-decode-dump/1 document and return its path",
                Effect.READ,
                object("{\"layer_id\":{\"type\":\"integer\",\"description\":\"From layerAdd or layerList\"},"
                        + "\"frame\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"Frame number, 0 is the first; default the frame on screen\"}}", "layer_id"),
                out("{\"path\":{\"type\":\"string\"},\"format\":{\"type\":\"string\"},\"frame\":{\"type\":\"integer\"},\"time\":{\"type\":\"string\"}}"),
                DataCommands::frameGet, () -> true));
        CommandRegistry.add(new CommandSpec("skyArray",
                "Resample every image layer that is on to one plane-of-sky grid (solar radii, north up) and write a FITS array per frame for NumPy and matplotlib,"
                        + " in physical values, in a new folder under Exports; the selected layer gives the times",
                Effect.WRITE,
                object("{\"layers\":{\"type\":\"string\",\"enum\":[\"separate\",\"flat\"],\"description\":\"separate (default): layers x rows x columns; flat: rows x columns, the topmost layer with data in each pixel\"},"
                        + "\"frames\":{\"type\":\"string\",\"enum\":[\"current\",\"movie\"],\"description\":\"The frame on screen (default) or every frame of the selected layer\"},"
                        + "\"field\":{\"type\":\"string\",\"enum\":[\"view\",\"all\",\"radius\"],\"description\":\"What the view shows (default), the widest layer, or a square of radius_rsun about the Sun\"},"
                        + "\"radius_rsun\":{\"type\":\"number\",\"exclusiveMinimum\":0,\"maximum\":10000,\"description\":\"Half the side of the field, solar radii; giving it means field radius, which needs it\"},"
                        + "\"long_side\":{\"type\":\"integer\",\"minimum\":16,\"maximum\":8192,\"description\":\"Pixels along the longer side; default 2048\"},"
                        + "\"count_rate\":{\"type\":\"boolean\",\"description\":\"Divide raw counts by the exposure time (default true); other units are left as they are\"},"
                        + "\"originals\":{\"type\":\"boolean\",\"description\":\"Also write the original frames, not resampled (default true)\"}}"),
                out("{\"path\":{\"type\":\"string\",\"description\":\"The folder\"},\"files\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"description\":\"One FITS array per frame, in time order\"},"
                        + "\"shape\":{\"type\":\"array\",\"items\":{\"type\":\"integer\"}},\"extent_rsun\":{\"type\":\"array\",\"items\":{\"type\":\"number\"},\"description\":\"imshow's extent\"},"
                        + "\"layers\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"units\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"description\":\"Each layer's, in the first frame\"},"
                        + "\"warnings\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}}"),
                DataCommands::skyArray, () -> true));
        CommandRegistry.add(new CommandSpec("layerBackground",
                "Choose the background taken off a FITS layer's frames: off, an archive's, the user's own files, or one built from the layer's own frames by a chosen method",
                Effect.WRITE,
                object("{\"layer_id\":{\"type\":\"integer\",\"description\":\"From layerAdd or layerList\"},"
                        + "\"source\":{\"type\":\"string\",\"enum\":[\"off\",\"archive\",\"nearest\",\"file\",\"pair\",\"movie\"],\"description\":\"archive: NRL's monthly images, "
                        + "blended in time (LASCO, and raw STEREO COR1 and COR2). nearest: the closest one alone (LASCO). file, pair: FITS files given in files. "
                        + "movie: built from this layer's frames, or a set built before when files names its background.json\"},"
                        + "\"files\":{\"type\":\"array\",\"maxItems\":2,\"items\":{\"type\":\"string\"},\"description\":\"Paths on this computer\"},"
                        + "\"method\":{\"type\":\"string\",\"enum\":" + backgroundMethods() + ",\"description\":\"For movie; default percentile\"},"
                        + "\"value\":{\"type\":\"number\",\"description\":\"What the method takes: percentile 0.5 to 100 (default 5), rank k (2), "
                        + "clipped_mean standard deviations (3), quietest percent of frames (20), pca components 1 to 6 (1)\"},"
                        + "\"scope\":{\"type\":\"string\",\"enum\":[\"stride\",\"every_frame\",\"whole_video\"],\"description\":\"For movie: a background every stride_hours, blended (default); "
                        + "one per frame; one for all. pca ignores it and uses every frame\"},"
                        + "\"window_hours\":{\"type\":\"number\",\"exclusiveMinimum\":0,\"description\":\"Frames each background draws on, centred; default 36\"},"
                        + "\"stride_hours\":{\"type\":\"number\",\"exclusiveMinimum\":0,\"description\":\"Default 1\"}}", "layer_id", "source"),
                out("{\"source\":{\"type\":\"string\"},\"manifest\":{\"type\":\"string\",\"description\":\"The built set's background.json, for movie\"}}"),
                DataCommands::layerBackground, () -> true));
        CommandRegistry.add(new CommandSpec("timeHeightMap",
                "Build a time-height map from a layer's FITS physical values (mean of the pixels in a position-angle wedge, binned by "
                        + "plane-of-sky height or elongation, per frame), write it as FITS with a CSV and a PNG beside it, and fit points on it for speed (HS-14)",
                Effect.WRITE,
                object("{\"layer_id\":{\"type\":\"integer\",\"description\":\"From layerAdd or layerList; its frames must be FITS files on this computer\"},"
                        + "\"pa_from\":{\"type\":\"number\",\"description\":\"Position angle where the wedge starts, degrees counter-clockwise from solar north through east\"},"
                        + "\"pa_to\":{\"type\":\"number\",\"description\":\"Where it ends; less than pa_from wraps through north\"},"
                        + "\"h_min\":{\"type\":\"number\",\"description\":\"Lowest height, in the axis's unit\"},"
                        + "\"h_max\":{\"type\":\"number\",\"description\":\"Highest height, in the axis's unit\"},"
                        + "\"bins\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":4000,\"description\":\"Height bins; default 200\"},"
                        + "\"axis\":{\"type\":\"string\",\"enum\":[\"rsun\",\"elongation\"],\"description\":\"rsun: plane-of-sky height in solar radii (default); elongation: degrees from Sun centre\"},"
                        + "\"points\":{\"type\":\"array\",\"items\":{\"type\":\"array\",\"items\":{\"type\":\"number\"},\"minItems\":2,\"maxItems\":2},"
                        + "\"description\":\"[seconds from the first frame, height] pairs on a feature, drawn on the PNG and fitted when fit is given\"},"
                        + "\"fit\":{\"type\":\"string\",\"enum\":[\"line\",\"parabola\"],\"description\":\"Fit the points: line for speed, parabola for speed and acceleration\"},"
                        + "\"grey\":{\"type\":\"string\",\"enum\":[\"linear\",\"log\",\"median\"],\"description\":\"The PNG's grey: linear (default), log, or each height over its median in time\"},"
                        + "\"timeline_height\":{\"type\":\"number\",\"description\":\"Also add the map's row at this height, against time, as a band in the timeline panel\"},"
                        + "\"path\":{\"type\":\"string\",\"description\":\"Where to write the FITS; the CSV and PNG go beside it. Default a new file in the Exports folder\"}}",
                        "layer_id", "pa_from", "pa_to", "h_min", "h_max"),
                out("{\"path\":{\"type\":\"string\"},\"csv\":{\"type\":\"string\"},\"png\":{\"type\":\"string\"},\"frames\":{\"type\":\"integer\"},"
                        + "\"bins\":{\"type\":\"integer\"},\"unit\":{\"type\":\"string\"},\"rsun_km\":{\"type\":\"number\"},"
                        + "\"notes\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"fit\":{\"type\":\"object\"},\"fit_note\":{\"type\":\"string\"},"
                        + "\"timeline\":{\"type\":\"string\",\"description\":\"added, or why the row was not\"}}"),
                DataCommands::timeHeightMap, () -> true));
        CommandRegistry.add(new CommandSpec("regionStats",
                "Statistics of a layer's FITS physical values in a region of the sky, per frame (a light curve): mean, median, total, min, max, std (ddof 0) "
                        + "and the valid pixel count, written as CSV and returned; a pixel counts when its centre is in the region, NaN and infinite pixels are left out (HS-14)",
                Effect.WRITE,
                object("{\"layer_id\":{\"type\":\"integer\",\"description\":\"From layerAdd or layerList; its frames must be FITS files on this computer\"},"
                        + "\"region\":{\"type\":\"object\",\"description\":\"shape rectangle (tx_min, tx_max, ty_min, ty_max, arcsec), circle (tx, ty, radius, arcsec) "
                        + "or sector (pa_from, pa_to in degrees counter-clockwise from solar north; h_min, h_max in plane-of-sky R_sun)\","
                        + "\"properties\":{\"shape\":{\"type\":\"string\",\"enum\":[\"rectangle\",\"circle\",\"sector\"]}},\"required\":[\"shape\"]},"
                        + "\"statistic\":{\"type\":\"string\",\"enum\":[\"mean\",\"median\",\"total\",\"min\",\"max\",\"std\",\"valid\"],"
                        + "\"description\":\"The one the PNG plots; default mean\"},"
                        + "\"png\":{\"type\":\"boolean\",\"description\":\"Also write a PNG of the plot beside the CSV\"},"
                        + "\"timeline\":{\"type\":\"boolean\",\"description\":\"Also add the statistic as a band in the timeline panel, kept in the session\"},"
                        + "\"path\":{\"type\":\"string\",\"description\":\"Where to write the CSV; default a new file in the Exports folder\"}}",
                        "layer_id", "region"),
                out("{\"path\":{\"type\":\"string\"},\"png\":{\"type\":\"string\"},\"unit\":{\"type\":\"string\"},\"region\":{\"type\":\"object\"},"
                        + "\"notes\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"rows\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}}}"),
                DataCommands::regionStats, () -> true));
        CommandRegistry.add(new CommandSpec("previewRender",
                "Render the scene as an export would, to a PNG in Studio's cache (not among the exports), and return its path", Effect.READ,
                object("{\"long_side\":{\"type\":\"integer\",\"minimum\":16,\"description\":\"Pixels on the long side; omit for the export size in the settings\"}}"),
                out("{\"path\":{\"type\":\"string\"}}"),
                args -> record(ViewState.RecordingMode.SHOT, args.optInt("long_side", 0), null), () -> true));
        CommandRegistry.add(new CommandSpec("sessionLoad",
                "Load a scene from a session file (.jhv), a session data archive (.data.zip) or an export's processing record (.hfrec); "
                        + "a record opens in a new window by default and checks its picture against the record's, one frame of a movie unless range", Effect.DESTRUCTIVE,
                object("{\"path\":{\"type\":\"string\",\"description\":\"The .jhv, .data.zip or .hfrec to load\"},"
                        + "\"window\":{\"enum\":[\"this\",\"new\"],\"description\":\"Where to load it; a record defaults to new, anything else to this\"},"
                        + "\"range\":{\"type\":\"boolean\",\"description\":\"A movie record: load every frame, not the one checked\"}}", "path"),
                out("{\"path\":{\"type\":\"string\"},\"window\":{\"type\":\"string\"},\"notes\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}}"),
                DataCommands::sessionLoad, () -> true));
        CommandRegistry.add(new CommandSpec("exportStill", "Export the frame on screen as a PNG, with its processing record beside it", Effect.WRITE,
                object("{\"path\":{\"type\":\"string\",\"description\":\"Where to write the PNG\"},"
                        + "\"long_side\":{\"type\":\"integer\",\"minimum\":16,\"description\":\"Pixels on the long side; omit for the export size in the settings\"},"
                        + BUNDLE_DATA + "}", "path"),
                out("{\"path\":{\"type\":\"string\"}}"),
                args -> record(ViewState.RecordingMode.SHOT, args.optInt("long_side", 0), Path.of(args.getString("path")), bundleData(args)), () -> true));
        CommandRegistry.add(new CommandSpec("exportMovie",
                "Export the loaded frames as a movie in the format the settings choose (recordingSet changes it), with its processing record beside it: "
                        + "one loop, or swing (forward then back), once or until recordStop. None of the person's settings is changed", Effect.WRITE,
                object("{\"path\":{\"type\":\"string\",\"description\":\"Where to write the movie\"},"
                        + "\"long_side\":{\"type\":\"integer\",\"minimum\":16,\"description\":\"Pixels on the long side; omit for the export size in the settings\"},"
                        + "\"aspect\":{\"type\":\"string\",\"enum\":" + enumNames(ViewState.RecordingAspect.values())
                        + ",\"description\":\"The output shape; omit for the one in the settings\"},"
                        + "\"output\":{\"type\":\"string\",\"enum\":[\"loop\",\"swing\"],\"description\":\"loop plays the frames forward; swing forward, then back to the first. Default loop\"},"
                        + "\"repeat\":{\"type\":\"string\",\"enum\":[\"once\",\"until_stopped\"],\"description\":\"once answers when the file is written; "
                        + "until_stopped keeps recording, answers at once, and recordStop ends it and answers with the file. Default once\"},"
                        + "\"fps\":{\"type\":\"integer\",\"minimum\":" + ViewState.PLAYBACK_SPEED_MIN + ",\"maximum\":" + ViewState.PLAYBACK_SPEED_MAX
                        + ",\"description\":\"Frames per second in the file (the playback rate in frames per second while it records); omit for the Play rate\"},"
                        + BUNDLE_DATA + "}", "path"),
                out("{\"path\":{\"type\":\"string\"},\"frames\":{\"type\":\"integer\"},\"recording\":{\"type\":\"boolean\",\"description\":\"until_stopped: still recording\"}}"),
                DataCommands::exportMovie, () -> true));
    }

    // layers --------------------------------------------------------------------------------------

    private static JSONObject layerAdd(JSONObject args) {
        String source = args.getString("source");
        String wait = args.optString("wait", "all");
        String start = args.getString("start"), end = args.getString("end");
        CompletableFuture<JSONObject> done = new CompletableFuture<>();
        if (source.equals("jp2")) {
            JSONObject request = new JSONObject().put("dataset", args.getString("dataset")).put("startTime", start).put("endTime", end);
            if (args.has("observatory"))
                request.put("observatory", args.getString("observatory"));
            if (args.has("cadence_s"))
                request.put("cadence", args.getInt("cadence_s"));
            APIRequest req = APIRequest.fromRequestJson(request); // IllegalArgumentException when nothing matches
            ImageLayer layer = ImageLayer.create(null);
            layer.load(req);
            awaitLoad(layer, wait, done);
        } else {
            String dataset = args.getString("dataset");
            FitsLibraryDatasetLoad.load(dataset, start, end, args.opt("image")).whenComplete((layer, failed) -> {
                if (failed != null)
                    done.completeExceptionally(new IllegalArgumentException(message(failed)));
                else if (layer == null)
                    done.completeExceptionally(new IllegalArgumentException("nothing to load"));
                else {
                    rememberLibraryQuery(layer, dataset, start, end);
                    awaitLoad(layer, wait, done);
                }
            });
        }
        return new Dispatch.Deferred(done);
    }

    /**
     * Lists the archive as the PUNCH dialog does, then loads through PunchClient.submitLoad, so the
     * layer keeps its query (time-range following, missing-frame refresh) and gets the shared range.
     * ponytail: if the loader itself yields no layer, submitLoad never calls back and the caller waits
     * out Dispatch.DEFERRED_TIMEOUT_S; a failure callback on submitLoad would answer sooner.
     */
    private static JSONObject layerAddPunch(JSONObject args) {
        String level = args.getString("level"), product = args.getString("product").trim().toUpperCase(Locale.ROOT);
        long start = milli(args.getString("start")), end = milli(args.getString("end"));
        if (end <= start)
            throw new IllegalArgumentException("end must be after start");
        String asked = args.optString("version", "");
        String version = asked.isBlank() || asked.equalsIgnoreCase("latest") ? PunchClient.LATEST_VERSION : asked.trim();
        long cadence = 1000L * args.optInt("cadence_s", 0);
        String wait = args.optString("wait", "all");
        CompletableFuture<JSONObject> done = new CompletableFuture<>();
        PunchClient.submitSearchTime(new PunchClient.ReceiverItems() {
            @Override
            public void setPunchResponseItems(List<PunchClient.DataItem> items) {
                if (items.isEmpty()) {
                    done.completeExceptionally(new IllegalArgumentException("no PUNCH L" + level + " " + product + " " + version
                            + " frames between " + TimeUtils.format(start) + " and " + TimeUtils.format(end)));
                    return;
                }
                List<URI> uris = items.stream().map(PunchClient.DataItem::uri).toList();
                Task.submitBackground(() -> PlaneChoice.imageParams(uris.getFirst(), args.opt("image")),
                        params -> PunchClient.submitLoad(items, level, product, start, end, cadence, version, layer -> awaitLoad(layer, wait, done), params),
                        t -> done.completeExceptionally(t instanceof IllegalArgumentException ? t : new IllegalStateException(message(t), t)));
            }

            @Override
            public void setPunchResponseFailed(String reason) {
                done.completeExceptionally(new IllegalStateException(reason));
            }
        }, level, product, start, end, cadence, version);
        return new Dispatch.Deferred(done);
    }

    private static final java.util.regex.Pattern OPENABLE = java.util.regex.Pattern.compile(
            "(?i).+\\.(fits|fts|fit|fits\\.gz|fts\\.gz|fit\\.gz|jp2|jpx)$");

    private static JSONObject layerOpenFiles(JSONObject args) {
        List<URI> uris = new ArrayList<>();
        JSONArray paths = args.getJSONArray("paths");
        for (int i = 0; i < paths.length(); i++) {
            File f = new File(paths.getString(i));
            if (f.isDirectory()) {
                File[] inside = f.listFiles(c -> c.isFile() && OPENABLE.matcher(c.getName()).matches());
                if (inside == null || inside.length == 0)
                    throw new IllegalArgumentException("no FITS or JPEG 2000 files in " + f);
                java.util.Arrays.sort(inside);
                for (File c : inside)
                    uris.add(c.toURI());
            } else if (f.isFile())
                uris.add(f.toURI());
            else
                throw new IllegalArgumentException("no file or folder " + f);
        }
        String wait = args.optString("wait", "all");
        CompletableFuture<JSONObject> done = new CompletableFuture<>();
        JSONObject imageParams = PlaneChoice.imageParams(uris.getFirst(), args.opt("image"));
        Commands.loadImage(uris, imageParams).whenComplete((layer, failed) -> {
            if (failed != null)
                done.completeExceptionally(new IllegalStateException(message(failed), failed));
            else if (layer == null)
                done.completeExceptionally(new IllegalArgumentException("nothing in those files could be opened"));
            else
                awaitLoad(layer, wait, done);
        });
        return new Dispatch.Deferred(done);
    }

    private static long milli(String time) {
        try {
            return new JHVTime(time).milli;
        } catch (java.time.DateTimeException e) {
            throw new IllegalArgumentException("'" + time + "' is not a UTC time; " + TIME_DESC);
        }
    }

    private static JSONObject layerReload(JSONObject args) {
        ImageLayer layer = layer(args);
        String wait = args.optString("wait", "all");
        CompletableFuture<JSONObject> done = new CompletableFuture<>();
        LibraryQuery query = libraryQueries.get(layer);
        if (query != null) {
            FitsLibraryDatasetLoad.uris(query.dataset(), query.start(), query.end()).whenComplete((uris, failed) -> {
                if (failed != null) {
                    done.completeExceptionally(new IllegalArgumentException(message(failed)));
                    return;
                }
                layer.load(uris);
                awaitLoad(layer, wait, done);
            });
        } else if (layer.getView().getAPIRequest() != null) {
            throw new IllegalArgumentException("a jp2 layer streams from its server and has nothing to reload");
        } else {
            layer.reloadSources();
            awaitLoad(layer, wait, done);
        }
        return new Dispatch.Deferred(done);
    }

    /** A FITS library layer's query, kept so layerReload can ask the cache again. */
    private record LibraryQuery(String dataset, @Nullable String start, @Nullable String end) {}

    private static final Map<ImageLayer, LibraryQuery> libraryQueries = new WeakHashMap<>();

    /**
     * Fulfil {@code done} with the layer's description once it has loaded as far as {@code wait}
     * asks, or fail it when the layer leaves the scene first (an empty answer removes it).
     */
    private static void awaitLoad(ImageLayer layer, String wait, CompletableFuture<JSONObject> done) {
        if (wait.equals("none")) {
            done.complete(describe(layer));
            return;
        }
        Timer timer = new Timer(POLL_MS, null);
        timer.addActionListener(e -> {
            if (!Layers.getImageLayers().contains(layer)) {
                timer.stop();
                done.completeExceptionally(new IllegalStateException("the layer was removed before it loaded (no data in range?)"));
            } else if (wait.equals("first") ? layer.hasPixels() : layer.hasPixels() && layer.isViewLoadFinished()) {
                timer.stop();
                done.complete(describe(layer));
            }
        });
        timer.start();
    }

    static synchronized int id(ImageLayer layer) {
        return ids.computeIfAbsent(layer, l -> nextId.getAndIncrement());
    }

    private static synchronized ImageLayer layer(JSONObject args) {
        int wanted = args.getInt("layer_id");
        for (ImageLayer layer : Layers.getImageLayers())
            if (ids.containsKey(layer) && ids.get(layer) == wanted)
                return layer;
        throw new IllegalArgumentException("no layer with id " + wanted + "; layerList gives the ids");
    }

    static JSONObject describe(ImageLayer layer) {
        View view = layer.getView();
        boolean pixels = layer.hasPixels();
        JSONObject o = new JSONObject()
                .put("layer_id", id(layer))
                .put("name", layer.getName())
                .put("frames", pixels ? view.getMaximumFrameNumber() + 1 : 0)
                .put("loading", layer.isLoadingView() || !layer.isViewLoadFinished())
                .put("active", layer == Layers.getActiveImageLayer())
                .put("source", view.getAPIRequest() != null ? "jp2" : view.hasFITS() ? "fits" : "file")
                .put("filter", lower(layer.getFilter().name()))
                .put("chain", chainJson(layer.getFilterChain()));
        if (pixels) {
            o.put("start", TimeUtils.format(view.getFirstTime().milli));
            o.put("end", TimeUtils.format(view.getLastTime().milli));
            o.put("frame", view.getCurrentFrameNumber());
        }
        return o;
    }

    static void rememberLibraryQuery(ImageLayer layer, String dataset, @Nullable String start, @Nullable String end) {
        synchronized (DataCommands.class) {
            libraryQueries.put(layer, new LibraryQuery(dataset, start, end));
        }
    }

    // frames --------------------------------------------------------------------------------------

    private static JSONObject skyArray(JSONObject args) {
        org.helioviewer.jhv.gui.SkyArrayExport.Field field = switch (args.optString("field", args.has("radius_rsun") ? "radius" : "view")) {
            case "all" -> org.helioviewer.jhv.gui.SkyArrayExport.Field.ALL;
            case "radius" -> org.helioviewer.jhv.gui.SkyArrayExport.Field.RADIUS;
            default -> org.helioviewer.jhv.gui.SkyArrayExport.Field.VIEW;
        };
        org.helioviewer.jhv.io.SkyArray.Request request = org.helioviewer.jhv.gui.SkyArrayExport.request(new org.helioviewer.jhv.gui.SkyArrayExport.Options(
                args.optString("layers", "separate").equals("flat"), args.optInt("long_side", org.helioviewer.jhv.gui.SkyArrayExport.DEFAULT_SIDE), field,
                args.optDouble("radius_rsun", 0), args.optString("frames", "current").equals("movie"), args.optBoolean("count_rate", true), args.optBoolean("originals", true)));
        Path folder;
        try {
            folder = org.helioviewer.jhv.gui.SkyArrayExport.folder();
        } catch (IOException e) {
            throw new IllegalStateException("cannot make a folder in Exports: " + e.getMessage());
        }
        CompletableFuture<JSONObject> done = new CompletableFuture<>();
        Task.submitBackground(() -> org.helioviewer.jhv.io.SkyArray.write(request, folder, org.helioviewer.jhv.movie.Provenance.session(), n -> {}, done::isCancelled), m -> {
            JSONArray files = new JSONArray(), units = new JSONArray(), frames = m.getJSONArray("frames");
            for (int i = 0; i < frames.length(); i++)
                files.put(folder.resolve(frames.getJSONObject(i).getString("file")).toString());
            for (Object l : frames.getJSONObject(0).getJSONArray("layers"))
                units.put(((JSONObject) l).getString("unit"));
            done.complete(new JSONObject().put("path", folder.toString()).put("files", files).put("shape", m.getJSONArray("shape"))
                    .put("extent_rsun", m.getJSONArray("extent_rsun")).put("layers", m.getJSONArray("layers")).put("units", units).put("warnings", m.getJSONArray("warnings")));
        }, done::completeExceptionally);
        return new Dispatch.Deferred(done);
    }

    private static String backgroundMethods() {
        JSONArray names = new JSONArray();
        for (BackgroundMethod m : BackgroundMethod.values())
            names.put(lower(m.name()));
        return names.toString();
    }

    /** Runs {@code next} on the EDT once every frame of the layer has loaded, or fails {@code done}. */
    private static void whenLoaded(ImageLayer layer, CompletableFuture<?> done, Runnable next) {
        CompletableFuture<JSONObject> loaded = new CompletableFuture<>();
        awaitLoad(layer, "all", loaded);
        loaded.whenComplete((ok, failed) -> {
            if (failed != null)
                done.completeExceptionally(failed);
            else
                next.run();
        });
    }

    private static JSONObject layerBackground(JSONObject args) {
        ImageLayer layer = layer(args);
        if (!layer.hasPixels())
            throw new IllegalStateException("the layer has no frames yet");
        if (!layer.getView().hasFITS())
            throw new IllegalArgumentException("a background is taken off FITS values; this layer is not FITS");
        String source = args.getString("source");
        JSONArray files = args.optJSONArray("files", new JSONArray());
        int wanted = switch (source) {
            case "file" -> 1;
            case "pair" -> 2;
            case "movie" -> Math.min(files.length(), 1);
            default -> 0;
        };
        if (files.length() != wanted)
            throw new IllegalArgumentException("source " + source + " takes " + wanted + " file(s), not " + files.length());
        for (Object f : files)
            if (!new File((String) f).isFile())
                throw new IllegalArgumentException("no such file: " + f);
        JSONObject answer = new JSONObject().put("source", source);
        if (source.equals("off")) {
            BackgroundPanel.setSubtract(layer, false);
            return answer;
        }
        if (source.equals("movie") && files.isEmpty()) {
            BackgroundMethod method = BackgroundMethod.valueOf(args.optString("method", "percentile").toUpperCase(java.util.Locale.ROOT));
            double hour = 3_600_000;
            MovieBackground.Recipe recipe = new MovieBackground.Recipe(method, method.takesValue() ? args.optDouble("value", method.defaultValue) : 0,
                    Math.round(args.optDouble("window_hours", 36) * hour), Math.round(args.optDouble("stride_hours", 1) * hour),
                    MovieBackground.Scope.valueOf(args.optString("scope", "stride").toUpperCase(java.util.Locale.ROOT)), BackgroundPanel.channel(layer));
            CompletableFuture<JSONObject> done = new CompletableFuture<>();
            whenLoaded(layer, done, () -> BackgroundPanel.build(layer, recipe, n -> {
                        if (done.isCancelled()) // timed out
                            throw new java.util.concurrent.CancellationException("nobody is waiting for this background");
                    },
                    manifest -> whenLoaded(layer, done, () -> done.complete(answer.put("manifest", manifest.getPath()))), done::completeExceptionally));
            return new Dispatch.Deferred(done);
        }
        LascoBackground.Mode mode = switch (source) {
            case "nearest" -> LascoBackground.Mode.NEAREST;
            case "file" -> LascoBackground.Mode.LOCAL_FILE;
            case "pair" -> LascoBackground.Mode.LOCAL_PAIR;
            case "movie" -> LascoBackground.Mode.MOVIE_SERIES;
            default -> LascoBackground.Mode.ARCHIVE;
        };
        if (source.equals("archive") && !BackgroundPanel.hasArchive(layer) || source.equals("nearest") && !BackgroundPanel.hasBackground(layer))
            throw new IllegalArgumentException("no archive publishes a background for " + layer.getName() + "; use movie, file or pair");
        BackgroundPanel.setChoice(layer, new LascoBackground.Choice(mode, files.optString(0), files.optString(1)));
        return answer;
    }

    private static JSONObject timeHeightMap(JSONObject args) {
        ImageLayer layer = layer(args);
        List<File> files = org.helioviewer.jhv.io.FitsExport.fitsFiles(layer.getSourceUris(), org.helioviewer.jhv.io.NetFileCache::cachedFile);
        if (files.isEmpty())
            throw new IllegalArgumentException("timeHeightMap reads the layer's FITS files on this computer; this layer has none");
        org.helioviewer.jhv.movie.TimeHeight.Spec spec = new org.helioviewer.jhv.movie.TimeHeight.Spec(args.getDouble("pa_from"), args.getDouble("pa_to"),
                args.getDouble("h_min"), args.getDouble("h_max"), args.optInt("bins", 200),
                args.optString("axis", "rsun").equals("elongation") ? org.helioviewer.jhv.movie.TimeHeight.Axis.ELONGATION : org.helioviewer.jhv.movie.TimeHeight.Axis.RSUN);
        List<double[]> points = new ArrayList<>();
        JSONArray pts = args.optJSONArray("points");
        if (pts != null)
            for (int i = 0; i < pts.length(); i++)
                points.add(new double[]{pts.getJSONArray(i).getDouble(0), pts.getJSONArray(i).getDouble(1)});
        int order = switch (args.optString("fit", "")) {
            case "line" -> 1;
            case "parabola" -> 2;
            default -> 0;
        };
        int grey = switch (args.optString("grey", "linear")) {
            case "log" -> 1;
            case "median" -> 2;
            default -> 0;
        };
        Path fits = args.has("path") ? Path.of(args.getString("path")) : Path.of(Directories.EXPORTS.getPath(), "timeheight-"
                + java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.now()) + ".fits");
        CompletableFuture<JSONObject> done = new CompletableFuture<>();
        java.util.Set<Long> skip = java.util.Set.copyOf(layer.getSkippedFrames());
        Task.submitBackground(() -> org.helioviewer.jhv.movie.TimeHeight.build(files, spec, skip, n -> {}, () -> false, x -> {}), r -> {
            try {
                done.complete(org.helioviewer.jhv.gui.dialog.TimeHeightWindow.write(r, points, order, grey, fits,
                        args.has("timeline_height") ? args.getDouble("timeline_height") : null, layer.getName()));
            } catch (IOException | RuntimeException e) { // nom.tam's FitsException is a RuntimeException
                done.completeExceptionally(e);
            }
        }, done::completeExceptionally);
        return new Dispatch.Deferred(done);
    }

    private static JSONObject regionStats(JSONObject args) {
        ImageLayer layer = layer(args);
        List<File> files = org.helioviewer.jhv.io.FitsExport.fitsFiles(layer.getSourceUris(), org.helioviewer.jhv.io.NetFileCache::cachedFile);
        if (files.isEmpty())
            throw new IllegalArgumentException("regionStats reads the layer's FITS files on this computer; this layer has none");
        org.helioviewer.jhv.image.RegionStats.Region region = org.helioviewer.jhv.image.RegionStats.Region.fromJson(args.getJSONObject("region"));
        String stat = args.optString("statistic", "mean");
        if (!org.helioviewer.jhv.image.RegionStats.STATISTICS.contains(stat))
            throw new IllegalArgumentException("statistic is one of " + org.helioviewer.jhv.image.RegionStats.STATISTICS);
        boolean png = args.optBoolean("png", false);
        Path csv = args.has("path") ? Path.of(args.getString("path")) : Path.of(Directories.EXPORTS.getPath(), "region-"
                + java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.now()) + ".csv");
        CompletableFuture<JSONObject> done = new CompletableFuture<>();
        java.util.Set<Long> skip = java.util.Set.copyOf(layer.getSkippedFrames());
        Task.submitBackground(() -> org.helioviewer.jhv.image.RegionStats.lightCurve(files, region, skip, n -> {}, () -> false), s -> {
            try {
                done.complete(org.helioviewer.jhv.gui.dialog.LightCurveWindow.write(s, stat, csv, png, args.optBoolean("timeline", false), layer.getName()));
            } catch (IOException | RuntimeException e) { // nom.tam's FitsException is a RuntimeException
                done.completeExceptionally(e);
            }
        }, done::completeExceptionally);
        return new Dispatch.Deferred(done);
    }

    private static JSONObject frameGet(JSONObject args) {
        ImageLayer layer = layer(args);
        View view = layer.getView();
        if (!layer.hasPixels())
            throw new IllegalStateException("the layer has no frames yet");
        int frame = args.has("frame") ? args.getInt("frame") : view.getCurrentFrameNumber();
        if (frame > view.getMaximumFrameNumber())
            throw new IllegalArgumentException("frame " + frame + " is beyond the last frame, " + view.getMaximumFrameNumber());
        String key = view.frameKey(frame);
        File file = localFile(key);
        if (file == null || !view.hasFITS())
            throw new IllegalArgumentException("frameGet reads FITS files on this computer; this layer's frame is " + (key == null ? "not a file" : key));
        if (!layer.getFilterChain().isEmpty())
            throw new IllegalStateException("frameGet dumps the frame through one filter; this layer chains " + (layer.getFilterChain().size() + 1)
                    + ". Set filter with an empty chain first");
        ImageProcessingSettings.FITSParameters p = layer.getProcessingSettings().fitsParameters();
        if (!p.derived().isEmpty())
            throw new IllegalStateException("frameGet dumps one plane of the file; this layer shows a derived channel (" + p.derived()
                    + "). Choose a plane under Image first");
        String time = TimeUtils.format(view.getFrameTime(frame).milli);
        Path outDir = Path.of(Directories.CACHE.getPath(), "Dumps");
        CompletableFuture<JSONObject> done = new CompletableFuture<>();
        Task.submitBackground(() -> {
            Files.createDirectories(outDir);
            return DecodeDump.write(outDir, file, p.plane(), p.subtractBackground(), p.background(), lower(layer.getFilter().name()));
        }, path -> done.complete(new JSONObject().put("path", path.toString()).put("format", DecodeDump.FORMAT).put("frame", frame).put("time", time)),
                done::completeExceptionally);
        return new Dispatch.Deferred(done);
    }

    @Nullable
    private static File localFile(@Nullable String key) {
        if (key == null)
            return null;
        try {
            URI uri = new URI(key);
            return "file".equals(uri.getScheme()) ? new File(uri) : null;
        } catch (java.net.URISyntaxException | IllegalArgumentException e) {
            return null;
        }
    }

    // exports -------------------------------------------------------------------------------------

    /**
     * One recording, answered when the file is written. With {@code target} the export is copied
     * there with its processing record; without, the written file is moved into the cache (a
     * preview is not an export to keep) and its record goes with it.
     */
    private static final String BUNDLE_DATA = "\"bundle_data\":{\"type\":\"boolean\",\"description\":\"Write the local source files beside the export as <export>.data.zip"
            + " (a still: its frames and what they depend on; a movie: the layers' files). Omit to follow Bundle source data with export in the Record panel\"}";

    @Nullable
    private static Boolean bundleData(JSONObject args) {
        return args.has("bundle_data") ? args.getBoolean("bundle_data") : null;
    }

    private static JSONObject sessionLoad(JSONObject args) {
        Path path = Path.of(args.getString("path")).toAbsolutePath();
        if (!Files.isRegularFile(path))
            throw new IllegalArgumentException("no such file: " + path);
        String name = path.getFileName().toString();
        boolean record = org.helioviewer.jhv.movie.ExportReplay.isRecordName(name);
        String window = args.optString("window", record ? "new" : "this");
        boolean range = args.optBoolean("range", false);
        JSONObject result = new JSONObject().put("path", path.toString()).put("window", window);
        if (record && window.equals("new")) {
            org.helioviewer.jhv.gui.dialog.ExportReplayWindow.openInNewWindow(path, range);
            return result;
        }
        CompletableFuture<JSONObject> done = new CompletableFuture<>();
        org.helioviewer.jhv.app.Session.onNextStateLoad(ok -> {
            if (ok)
                done.complete(result);
            else
                done.completeExceptionally(new IllegalStateException("the scene could not be loaded"));
        });
        if (record) {
            try {
                org.helioviewer.jhv.movie.ExportReplay.Prepared p = org.helioviewer.jhv.movie.ExportReplay.prepare(
                        org.helioviewer.jhv.movie.ExportReplay.read(path), path, range,
                        Path.of(Directories.CACHE.getPath(), "ReplayData", ProcessingRecord.exportName(name)));
                result.put("notes", new JSONArray(p.notes()));
                Commands.loadState(null, p.session().toString());
            } catch (IOException e) {
                throw new IllegalArgumentException(e.getMessage());
            }
        } else
            Commands.loadState(path.toUri());
        return new Dispatch.Deferred(done);
    }

    private static JSONObject record(ViewState.RecordingMode mode, int longSide, @Nullable Path target) {
        return record(mode, longSide, target, null);
    }

    private static JSONObject record(ViewState.RecordingMode mode, int longSide, @Nullable Path target, @Nullable Boolean bundleData) {
        return record(mode, longSide, target, bundleData, null);
    }

    /** The answer of an exportMovie that records until stopped: recordStop hands it back. */
    private static final java.util.concurrent.atomic.AtomicReference<CompletableFuture<JSONObject>> openRecording = new java.util.concurrent.atomic.AtomicReference<>();

    private static JSONObject exportMovie(JSONObject args) {
        boolean swing = args.optString("output", "loop").equals("swing");
        boolean untilStopped = args.optString("repeat", "once").equals("until_stopped");
        ViewState.RecordingAspect aspect = args.has("aspect")
                ? ViewState.RecordingAspect.valueOf(args.getString("aspect").toUpperCase(java.util.Locale.ROOT)) : null;
        ViewState.PlaybackData before = ViewState.playbackData();
        // ponytail: the movie's advance mode and rate are the player's, so set them for this recording and put them back after
        ViewState.setPlaybackAdvanceMode(swing ? Player.AdvanceMode.Swing : Player.AdvanceMode.Loop);
        if (args.has("fps"))
            ViewState.setPlaybackSpeed(args.getInt("fps"), ViewState.PlaybackSpeedUnit.FRAMES_PER_SECOND);
        Runnable restore = () -> {
            ViewState.setPlaybackAdvanceMode(before.advanceMode() == Player.AdvanceMode.SwingDown ? Player.AdvanceMode.Swing : before.advanceMode());
            ViewState.setPlaybackSpeed(before.speed(), before.speedUnit());
        };
        JSONObject answer;
        try {
            answer = record(untilStopped ? ViewState.RecordingMode.FREE : ViewState.RecordingMode.LOOP, args.optInt("long_side", 0),
                    Path.of(args.getString("path")), bundleData(args), aspect);
        } catch (RuntimeException e) {
            restore.run();
            throw e;
        }
        CompletableFuture<JSONObject> done = ((Dispatch.Deferred) answer).future;
        done.whenComplete((r, e) -> java.awt.EventQueue.invokeLater(restore));
        if (!untilStopped || done.isDone()) // a start that failed answers with its failure
            return answer;
        openRecording.set(done);
        Commands.play(); // an unlimited recording records what plays
        return new JSONObject().put("path", Path.of(args.getString("path")).toAbsolutePath().toString()).put("recording", true);
    }

    /** recordStop: end the recording; an exportMovie until_stopped answers with its file, anything else at once. */
    static JSONObject stopRecording() {
        CompletableFuture<JSONObject> open = openRecording.getAndSet(null);
        ExportMovie.shallStop();
        return open == null ? new JSONObject() : new Dispatch.Deferred(open);
    }

    private static String enumNames(Enum<?>[] values) {
        JSONArray a = new JSONArray();
        for (Enum<?> v : values)
            a.put(v.name().toLowerCase(java.util.Locale.ROOT));
        return a.toString();
    }

    private static JSONObject record(ViewState.RecordingMode mode, int longSide, @Nullable Path target, @Nullable Boolean bundleData,
                                     @Nullable ViewState.RecordingAspect aspect) {
        ImageLayer active = Layers.getActiveImageLayer();
        if (active == null || !active.hasPixels())
            throw new IllegalStateException("nothing to render: no image layer with frames");
        if (ExportMovie.isRecording())
            throw new IllegalStateException("a recording is already in progress");
        CompletableFuture<JSONObject> done = new CompletableFuture<>();
        Commands.OperationContext context = new Commands.OperationContext(DataCommands.class, null, null, "api.export", (c, ok, message, output) -> {
            if (!ok || output == null) {
                done.completeExceptionally(new IllegalStateException(message == null || message.isBlank() ? "the recording failed" : message));
                return;
            }
            try {
                Path written = Path.of(output.contains("%04d") ? String.format(output, 1) : output);
                Path out;
                if (target != null) {
                    out = target.toAbsolutePath();
                    if (out.getParent() != null)
                        Files.createDirectories(out.getParent());
                    Files.copy(written, out, StandardCopyOption.REPLACE_EXISTING);
                    ProcessingRecord.copySidecar(written, out); // and the data archive beside it, when the export has one
                } else {
                    Path previews = Path.of(Directories.CACHE.getPath(), "Previews");
                    Files.createDirectories(previews);
                    out = previews.resolve(written.getFileName());
                    Files.move(written, out, StandardCopyOption.REPLACE_EXISTING);
                    Path sidecar = ProcessingRecord.existingSidecar(written);
                    if (sidecar != null)
                        Files.move(sidecar, ProcessingRecord.sidecar(out), StandardCopyOption.REPLACE_EXISTING);
                    Path archive = org.helioviewer.jhv.movie.ExportBundle.archivePath(written);
                    if (Files.isRegularFile(archive))
                        Files.move(archive, org.helioviewer.jhv.movie.ExportBundle.archivePath(out), StandardCopyOption.REPLACE_EXISTING);
                }
                JSONObject result = new JSONObject().put("path", out.toString());
                if (mode != ViewState.RecordingMode.SHOT)
                    result.put("frames", ExportMovie.framesCaptured()); // the trimmed range, not the whole layer
                done.complete(result);
            } catch (IOException | RuntimeException e) {
                done.completeExceptionally(new IllegalStateException("could not place the export: " + e.getMessage()));
            }
        });
        ExportMovie.startSized(context, mode, longSide, bundleData, aspect);
        return new Dispatch.Deferred(done);
    }

    private static JSONObject animate(JSONObject args) {
        if (args.has("tracks")) {
            JSONArray ja = args.getJSONArray("tracks");
            List<Track> tracks = new ArrayList<>(); // all of them read before anything changes
            for (int i = 0; i < ja.length(); i++) {
                Track track = track(ja.getJSONObject(i));
                if (tracks.stream().anyMatch(t -> t.paramKey.equals(track.paramKey)))
                    throw new IllegalArgumentException("two tracks move " + track.paramKey);
                tracks.add(track);
            }
            AutomationTimelineLayer.replaceAll(tracks);
        }
        JSONArray out = new JSONArray();
        for (Track track : Automation.getTracks()) {
            JSONArray keys = new JSONArray();
            for (Track.Key k : track.getKeys())
                keys.put(new JSONObject().put("time", TimeUtils.format(k.time())).put("value", k.value()).put("interp", lower(k.interp().name())));
            out.put(new JSONObject().put("param", track.paramKey).put("label", Automation.labelFor(track.paramKey)).put("keys", keys));
        }
        return new JSONObject().put("tracks", out);
    }

    private static Track track(JSONObject jo) {
        String param = jo.getString("param");
        if (jo.has("layer_id"))
            param = "layer:" + layer(jo).getId() + '/' + param;
        if (Automation.resolve(param) == null)
            throw new IllegalArgumentException("nothing to animate is called '" + param + "'");
        JSONArray keys = jo.getJSONArray("keys");
        if (keys.isEmpty())
            throw new IllegalArgumentException(param + ": give at least one key");
        Track track = new Track(param);
        for (int i = 0; i < keys.length(); i++) {
            JSONObject k = keys.getJSONObject(i);
            double value = k.getDouble("value");
            if (param.equals("display.warpOuterRadius"))
                cropRsun(value);
            else if (param.equals("display.warpLambda") && !(Math.abs(value) <= 1))
                throw new IllegalArgumentException(param + " runs from -1 to 1, not " + value);
            Track.Interp interp;
            try {
                interp = Track.Interp.valueOf(k.optString("interp", "linear").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("interp is linear, smooth or hold, not '" + k.optString("interp") + "'", e);
            }
            try {
                track.put(new Track.Key(new org.helioviewer.jhv.time.JHVTime(k.getString("time")).milli, value, interp));
            } catch (java.time.DateTimeException e) {
                throw new IllegalArgumentException("'" + k.getString("time") + "' is not a UTC time such as 2025-09-21T20:00:00", e);
            }
        }
        return track;
    }

    // small helpers -------------------------------------------------------------------------------

    private static JSONObject out(String properties) {
        return new JSONObject().put("type", "object").put("properties", new JSONObject(properties));
    }

    /** viewSet's crop_rsun: a radius above 1 solar radius, or "auto" (0, the whole loaded field). */
    private static double cropRsun(Object v) {
        if ("auto".equals(v))
            return 0;
        if (v instanceof Number n && n.doubleValue() > 1)
            return n.doubleValue();
        throw new IllegalArgumentException("crop_rsun must be a radius above 1 (solar radii) or \"auto\", not " + v);
    }

    private static String lower(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static ImageFilter.Type filter(String name) {
        for (ImageFilter.Type t : ImageFilter.Type.values())
            if (lower(t.name()).equals(name))
                return t;
        throw new IllegalArgumentException("no filter '" + name + "'");
    }

    // [{filter, strength}] to a chain; a stage the schema cannot refuse (the cap, which a setting moves) is refused here
    private static FilterChain chain(JSONArray stages) {
        if (stages.length() > FilterChain.maxExtraStages())
            throw new IllegalArgumentException("a chain holds at most " + FilterChain.maxStages() + " filters in all, the first one included; got "
                    + (stages.length() + 1));
        FilterChain out = FilterChain.EMPTY;
        for (int i = 0; i < stages.length(); i++) {
            JSONObject s = stages.getJSONObject(i);
            ImageFilter.Type type = filter(s.getString("filter"));
            if (type == ImageFilter.Type.None)
                throw new IllegalArgumentException("a chain stage needs a filter; leave it out of chain to drop it");
            double w = s.has("strength") ? s.getDouble("strength") : 1;
            if (!(w >= 0 && w <= 1))
                throw new IllegalArgumentException("strength " + w + " is outside 0 to 1");
            out = out.add(new FilterChain.Stage(type, (float) w));
        }
        return out;
    }

    static JSONArray chainJson(FilterChain chain) {
        JSONArray a = new JSONArray();
        for (FilterChain.Stage s : chain.stages())
            a.put(new JSONObject().put("filter", lower(s.type().name())).put("strength", FilterChain.exact(s.strength())));
        return a;
    }

    private static MapMode projection(String name) {
        for (MapMode m : MapMode.values())
            if (lower(m.name()).equals(lower(name)))
                return m;
        throw new IllegalArgumentException("no projection '" + name + "'");
    }

    private static String message(Throwable t) {
        Throwable cause = t instanceof java.util.concurrent.CompletionException && t.getCause() != null ? t.getCause() : t;
        return cause.getMessage() == null ? String.valueOf(cause) : cause.getMessage();
    }
}
