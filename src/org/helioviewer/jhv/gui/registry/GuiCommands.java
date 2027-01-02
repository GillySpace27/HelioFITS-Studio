package org.helioviewer.jhv.gui.registry;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.annotation.Nullable;

import org.helioviewer.jhv.app.Commands;
import org.helioviewer.jhv.app.state.ViewState;
import org.helioviewer.jhv.display.Display;
import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.display.interaction.CanvasKeys;
import org.helioviewer.jhv.display.interaction.Interaction;
import org.helioviewer.jhv.gui.component.MoviePanel;
import org.helioviewer.jhv.gui.component.StudyPanel;
import org.helioviewer.jhv.input.InputController;
import org.helioviewer.jhv.math.Vec3;
import org.helioviewer.jhv.movie.ExportFormat;
import org.helioviewer.jhv.movie.ExportMovie;
import org.helioviewer.jhv.movie.ExportPreset;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.study.Study;
import org.helioviewer.jhv.study.Sweep;

import org.json.JSONArray;
import org.json.JSONObject;

import static org.helioviewer.jhv.gui.registry.CommandRegistry.object;
import static org.helioviewer.jhv.gui.registry.CommandSpec.Effect;

/**
 * The commands that give a program what the Playback and Recording pane, the canvas keys and the
 * toolbar's tool buttons give a person (GuiApiParityCheck holds the two lists together): play rate,
 * end-of-movie mode and clock; the recording mode, size and encoding; export presets; stopping a
 * recording; turning, panning and the tool. Each calls what the control calls, so a value is refused
 * or clamped the same way on both paths. Enum values are the Java names in lower case.
 */
final class GuiCommands {

    static void register() {
        // ---- playback: the Play row of the pane, the transport, Cmd+Left/Right ----
        CommandRegistry.add(new CommandSpec("playbackGet", "The playback settings and state: rate, what the rate counts, what happens at the end, the clock, the trimmed range", Effect.READ,
                object("{}"),
                out("{\"speed\":{\"type\":\"integer\"},\"speed_unit\":{\"type\":\"string\"},\"advance_mode\":{\"type\":\"string\"},\"clock\":{\"type\":\"string\"},"
                        + "\"first_frame\":{\"type\":\"integer\"},\"last_frame\":{\"type\":\"integer\"},\"playing\":{\"type\":\"boolean\"},\"frames\":{\"type\":\"integer\"}}"),
                args -> playback(), () -> true));
        CommandRegistry.add(new CommandSpec("playbackSet",
                "Set playback as the Playback and Recording pane does: the Play rate and what it counts, what happens at the end of the movie (loop, stop, or swing: forward then back), "
                        + "the clock, the trimmed range (as Trim Start and Trim End), and play or pause", Effect.WRITE,
                object("{\"speed\":{\"type\":\"integer\",\"minimum\":" + ViewState.PLAYBACK_SPEED_MIN + ",\"maximum\":" + ViewState.PLAYBACK_SPEED_MAX
                        + ",\"description\":\"The Play rate, in speed_unit\"},"
                        + "\"speed_unit\":{\"type\":\"string\",\"enum\":" + names(ViewState.PlaybackSpeedUnit.values()) + ",\"description\":\"What the rate counts: frames, or solar minutes, hours or days of data, per second\"},"
                        + "\"advance_mode\":{\"type\":\"string\",\"enum\":[\"loop\",\"stop\",\"swing\"],\"description\":\"At the end: start again, stop, or play back down to the start and up again\"},"
                        + "\"clock\":{\"type\":\"string\",\"enum\":" + names(Player.Clock.values()) + ",\"description\":\"fixed ticks at exactly the rate; swingtimer is the older timer, which runs slow\"},"
                        + "\"first_frame\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"Trim: the first frame played\"},"
                        + "\"last_frame\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"Trim: the last frame played\"},"
                        + "\"playing\":{\"type\":\"boolean\",\"description\":\"Play (true) or pause (false)\"}}"),
                out("{}"), GuiCommands::playbackSet, () -> true));
        CommandRegistry.add(new CommandSpec("firstFrame", "Go to the first frame of the movie (its trimmed start), as Home on the canvas", Effect.WRITE,
                object("{}"), out("{}"), args -> {
                    Commands.firstFrame();
                    return new JSONObject();
                }, () -> true));
        CommandRegistry.add(new CommandSpec("lastFrame", "Go to the last frame of the movie (its trimmed end), as End on the canvas", Effect.WRITE,
                object("{}"), out("{}"), args -> {
                    Commands.lastFrame();
                    return new JSONObject();
                }, () -> true));

        // ---- the Study Manager's Resolution sweep row ----
        CommandRegistry.add(new CommandSpec("studyResolutionSweep",
                "Set the current study's resolution sweep, as the Study Manager's Resolution sweep row does: one picture per row at each long side; [] removes it",
                Effect.WRITE,
                object("{\"long_sides\":{\"type\":\"array\",\"items\":{\"type\":\"integer\",\"minimum\":1},\"description\":\"Long sides in pixels\"}}", "long_sides"),
                out("{}"), GuiCommands::studyResolutionSweep, () -> true));

        // ---- recording: the Record, Output, Preset, Format and Pixels rows and the boxes under them ----
        CommandRegistry.add(new CommandSpec("recordingGet", "The recording settings of the Playback and Recording pane", Effect.READ, object("{}"),
                out("{\"mode\":{\"type\":\"string\"},\"aspect\":{\"type\":\"string\"},\"long_side\":{\"type\":\"integer\"},\"format\":{\"type\":\"string\"},"
                        + "\"chroma\":{\"type\":\"string\"},\"depth\":{\"type\":\"string\"},\"all_intra\":{\"type\":\"boolean\"},\"include_timelines\":{\"type\":\"boolean\"},"
                        + "\"bundle_data\":{\"type\":\"boolean\"},\"live_changes\":{\"type\":\"boolean\"},\"canvas_at_size\":{\"type\":\"boolean\"},\"show_frame\":{\"type\":\"boolean\"},"
                        + "\"preset\":{\"type\":\"string\"},\"presets\":{\"type\":\"array\"},\"recording\":{\"type\":\"boolean\"}}"),
                args -> recording(), () -> true));
        CommandRegistry.add(new CommandSpec("recordingSet",
                "Set the recording as the Playback and Recording pane does, through its own controls: the mode (one_loop records the movie once through, unlimited until recordStop, "
                        + "screenshot one still), output aspect and long side, a preset, the format, colour sampling and depth, and the boxes under them. Kept, like a click in the pane", Effect.WRITE,
                object("{\"mode\":{\"type\":\"string\",\"enum\":[\"one_loop\",\"screenshot\",\"unlimited\"]},"
                        + "\"aspect\":{\"type\":\"string\",\"enum\":" + names(ViewState.RecordingAspect.values()) + ",\"description\":\"original is the window as it is on screen\"},"
                        + "\"long_side\":{\"type\":\"integer\",\"minimum\":16,\"description\":\"Pixels on the long side (clamped to what the GPU renders); not used with aspect original\"},"
                        + "\"preset\":{\"type\":\"string\",\"description\":\"An export preset by name (recordingGet lists them); applied before format, chroma and depth\"},"
                        + "\"format\":{\"type\":\"string\",\"enum\":" + names(ExportFormat.values()) + "},"
                        + "\"chroma\":{\"type\":\"string\",\"enum\":" + names(ExportFormat.Chroma.values()) + ",\"description\":\"One the format carries\"},"
                        + "\"depth\":{\"type\":\"string\",\"enum\":" + names(ExportFormat.Depth.values()) + ",\"description\":\"Bits per channel in the file; one the format and chroma carry\"},"
                        + "\"all_intra\":{\"type\":\"boolean\",\"description\":\"Every frame a keyframe\"},"
                        + "\"include_timelines\":{\"type\":\"boolean\",\"description\":\"Include the Timelines strip\"},"
                        + "\"bundle_data\":{\"type\":\"boolean\",\"description\":\"Bundle source data with export\"},"
                        + "\"live_changes\":{\"type\":\"boolean\",\"description\":\"Record live changes: the canvas keys keep working while recording\"},"
                        + "\"canvas_at_size\":{\"type\":\"boolean\",\"description\":\"Draw the canvas itself at the output size (the Output row's Canvas box)\"},"
                        + "\"show_frame\":{\"type\":\"boolean\",\"description\":\"Show the output's printable area on the canvas (the Record row's Frame button)\"}}"),
                out("{}"), GuiCommands::recordingSet, () -> true));
        CommandRegistry.add(new CommandSpec("exportPresetSave", "Save the current format, colour, depth and keyframe choice as an export preset, as the pane's Preset menu Save does; "
                + "a name in use is overwritten", Effect.WRITE,
                object("{\"name\":{\"type\":\"string\"},\"note\":{\"type\":\"string\",\"description\":\"What it is for, shown as its tooltip\"}}", "name"),
                out("{}"), args -> {
                    refuseWhileRecording();
                    MoviePanel.getInstance().savePreset(args.getString("name"), args.optString("note", ""));
                    return new JSONObject();
                }, () -> true));
        CommandRegistry.add(new CommandSpec("exportPresetDelete", "Delete a saved export preset, as the pane's Preset menu Delete does; a built-in one you overwrote goes back to its original, "
                + "and a built-in one cannot be deleted", Effect.DESTRUCTIVE,
                object("{\"name\":{\"type\":\"string\"}}", "name"),
                out("{}"), args -> {
                    refuseWhileRecording();
                    MoviePanel.getInstance().deletePreset(args.getString("name"));
                    return new JSONObject();
                }, () -> true));
        CommandRegistry.add(new CommandSpec("recordStop", "Stop the recording in progress, as the Record button does; the movie is written. For an exportMovie with repeat until_stopped, "
                + "answers with its path and frames once the file is written", Effect.WRITE, object("{}"),
                out("{\"path\":{\"type\":\"string\"},\"frames\":{\"type\":\"integer\"}}"), args -> {
                    if (!ExportMovie.isRecording())
                        throw new IllegalStateException("no recording is in progress");
                    return DataCommands.stopRecording();
                }, () -> true));

        // ---- the canvas: tool, turn, pan, restore scaling ----
        CommandRegistry.add(new CommandSpec("toolSet", "Choose the toolbar's pointer tool, as its Pan, Rotate and Axis buttons and the M key do", Effect.WRITE,
                object("{\"tool\":{\"type\":\"string\",\"enum\":[\"pan\",\"rotate\",\"axis\"]}}", "tool"),
                out("{}"), args -> {
                    InputController.setMode(Interaction.Mode.valueOf(args.getString("tool").toUpperCase(Locale.ROOT)));
                    return new JSONObject();
                }, () -> true));
        CommandRegistry.add(new CommandSpec("cameraTurn", "Turn the scene by angles, as W A S D Q E on the canvas do when held: pitch up, yaw right, roll counter-clockwise are positive. "
                + "In the 3D views it turns the camera; in Observer Sky pitch and yaw aim the look and roll does nothing", Effect.WRITE,
                object("{\"pitch_deg\":{\"type\":\"number\",\"description\":\"Positive moves the near side up (W)\"},"
                        + "\"yaw_deg\":{\"type\":\"number\",\"description\":\"Positive moves the near side right (D)\"},"
                        + "\"roll_deg\":{\"type\":\"number\",\"description\":\"Positive is counter-clockwise about the line of sight (Q)\"}}"),
                out("{}"), GuiCommands::cameraTurn, () -> true));
        CommandRegistry.add(new CommandSpec("cameraPan", "Move the view across the screen by pixels, as a drag with the Pan tool or Option with W A S D does", Effect.WRITE,
                object("{\"right_px\":{\"type\":\"number\",\"description\":\"Screen pixels to the right\"},\"up_px\":{\"type\":\"number\",\"description\":\"Screen pixels up\"}}"),
                out("{}"), args -> {
                    refuseKeysWhileRecording();
                    var camera = Display.getCamera();
                    double m = 1 / org.helioviewer.jhv.display.ViewportMath.getImagePixelFactor(camera, Display.getActiveViewport());
                    camera.setTranslation(camera.getTranslationX() + args.optDouble("right_px", 0) * m, camera.getTranslationY() + args.optDouble("up_px", 0) * m);
                    DisplayController.display();
                    return new JSONObject();
                }, () -> true));
        // ---- annotations: the Annotation palette and the toolbar's annotation menu ----
        CommandRegistry.add(new CommandSpec("annotationSet", "Set what Shift-drag draws on the canvas, as the Annotation palette does: the shape, its colour and line thickness", Effect.WRITE,
                object("{\"mode\":{\"type\":\"string\",\"enum\":" + names(org.helioviewer.jhv.annotation.AnnotationMode.values()) + "},"
                        + "\"color\":{\"type\":\"string\",\"enum\":" + names(org.helioviewer.jhv.annotation.Annotations.BASE_COLORS) + "},"
                        + "\"thickness\":{\"type\":\"integer\",\"minimum\":" + org.helioviewer.jhv.annotation.Annotations.MIN_THICKNESS
                        + ",\"maximum\":" + org.helioviewer.jhv.annotation.Annotations.MAX_THICKNESS + "}}"),
                out("{}"), args -> {
                    if (args.has("mode"))
                        ViewState.setAnnotationMode(byName(org.helioviewer.jhv.annotation.AnnotationMode.values(), args.getString("mode")));
                    if (args.has("color"))
                        org.helioviewer.jhv.annotation.Annotations.setBaseColor(byName(org.helioviewer.jhv.annotation.Annotations.BASE_COLORS, args.getString("color")));
                    if (args.has("thickness"))
                        org.helioviewer.jhv.annotation.Annotations.setThicknessValue(args.getInt("thickness"));
                    DisplayController.display();
                    return new JSONObject();
                }, () -> true));

        // ---- any layer's checkbox: the sidebar rows, the Grid and Camera palettes' switches ----
        CommandRegistry.add(new CommandSpec("layerShow", "Show or hide a layer by name, as its checkbox in the sidebar does (image layers, Grid, Viewpoint, Timestamp and the other overlays)", Effect.WRITE,
                object("{\"name\":{\"type\":\"string\",\"description\":\"The layer's name as the sidebar shows it\"},\"visible\":{\"type\":\"boolean\"}}", "name", "visible"),
                out("{}"), args -> {
                    String name = args.getString("name");
                    org.helioviewer.jhv.layers.Layer layer = org.helioviewer.jhv.layers.Layers.getLayers().stream().filter(l -> name.equals(l.getName())).findFirst()
                            .orElseThrow(() -> new IllegalArgumentException("no layer named '" + name + "'; layerList and the sidebar show the names"));
                    layer.setEnabled(args.getBoolean("visible"));
                    org.helioviewer.jhv.layers.Layers.fireLayerUpdated(layer);
                    DisplayController.render(1);
                    return new JSONObject();
                }, () -> true));

        // ---- the Timestamp layer's options, plus a caption line of the caller's own ----
        CommandRegistry.add(new CommandSpec("timestampSet", "Set the on-canvas timestamp as its layer options do (size, place, clock, the master layer's name) "
                + "and a caption line of your own under it, e.g. the instruments a composite shows; an empty caption removes it", Effect.WRITE,
                object("{\"show_name\":{\"type\":\"boolean\",\"description\":\"Append the master layer's name to the time\"},"
                        + "\"show_clock\":{\"type\":\"boolean\"},\"caption\":{\"type\":\"string\"},"
                        + "\"scale\":{\"type\":\"integer\",\"description\":\"Text size, as the options' slider\"},"
                        + "\"offset_x\":{\"type\":\"number\",\"minimum\":0,\"maximum\":1,\"description\":\"0 left, 1 right\"},"
                        + "\"offset_y\":{\"type\":\"number\",\"minimum\":0,\"maximum\":1,\"description\":\"0 bottom, 1 top\"}}"),
                out("{}"), args -> {
                    org.helioviewer.jhv.layers.TimestampLayer ts = org.helioviewer.jhv.layers.Layers.getLayers().stream()
                            .filter(org.helioviewer.jhv.layers.TimestampLayer.class::isInstance).map(org.helioviewer.jhv.layers.TimestampLayer.class::cast)
                            .findFirst().orElseThrow(() -> new IllegalArgumentException("no Timestamp layer in this scene"));
                    JSONObject patch = new JSONObject();
                    String[][] keys = {{"show_name", "showName"}, {"show_clock", "showClock"}, {"caption", "caption"},
                            {"scale", "scale"}, {"offset_x", "offsetX"}, {"offset_y", "offsetY"}};
                    for (String[] k : keys)
                        if (args.has(k[0]))
                            patch.put(k[1], args.get(k[0]));
                    ts.apply(patch);
                    org.helioviewer.jhv.layers.Layers.fireLayerUpdated(ts);
                    DisplayController.render(1);
                    return new JSONObject();
                }, () -> true));

        // ---- the interface mode: the Keybindings Manager's Hide column ----
        CommandRegistry.add(new CommandSpec("simplifiedSet", "Choose what the Simplified interface hides, as the Hide column of the Keybindings Manager does: commands by id, "
                + "each its menu item and its toolbar button. Answers with every command it hides now. No arguments only reads. simplifiedInterface switches the interface itself", Effect.WRITE,
                object("{\"hide\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"description\":\"Command ids to hide\"},"
                        + "\"show\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"description\":\"Command ids to keep on screen\"},"
                        + "\"reset\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"description\":\"Command ids to put back as the program came\"},"
                        + "\"quiet\":{\"type\":\"boolean\",\"description\":\"Leave out the + rows, the Advanced menus and the hidden buttons in More as well\"}}"),
                out("{\"hidden\":{\"type\":\"array\"},\"quiet\":{\"type\":\"boolean\"}}"), GuiCommands::simplifiedSet, () -> true));

        // ---- the View menu's switches, and the Colour palette's HDR controls ----
        CommandRegistry.add(new CommandSpec("displaySet", "Set the View menu's display switches (by ticking the menu items themselves, so the menu shows the change) and the HDR "
                + "brightness, mapping and knee of the View menu and the Colour palette", Effect.WRITE,
                object("{\"auto_reset_view\":{\"type\":\"boolean\",\"description\":\"Reset View for New Layers\"},"
                        + "\"white_background\":{\"type\":\"boolean\",\"description\":\"Use White Background\"},"
                        + "\"toolbar\":{\"type\":\"boolean\",\"description\":\"Show Toolbar\"},\"toolbar_text\":{\"type\":\"boolean\",\"description\":\"Show Toolbar Text\"},"
                        + "\"status_bar\":{\"type\":\"boolean\",\"description\":\"Show Status Bar\"},"
                        + "\"show_clipping\":{\"type\":\"boolean\",\"description\":\"Show Clipped Pixels\"},\"dither\":{\"type\":\"boolean\",\"description\":\"Dither Colour Banding\"},"
                        + "\"pixel_density\":{\"type\":\"boolean\",\"description\":\"Show Pixel Density\"},"
                        + "\"hdr_canvas\":{\"type\":\"boolean\",\"description\":\"HDR Canvas (takes effect at the next start)\"},"
                        + "\"hdr_brightness\":{\"anyOf\":[{\"type\":\"number\",\"minimum\":1},{\"type\":\"string\",\"enum\":[\"auto\"]}],"
                        + "\"description\":\"How far over SDR white the brightest data goes, as a factor (1 is off), or auto for the display's maximum\"},"
                        + "\"hdr_mapping\":{\"type\":\"string\",\"enum\":" + names(org.helioviewer.jhv.display.HdrGain.Mode.values()) + "},"
                        + "\"hdr_knee\":{\"type\":\"number\",\"minimum\":0,\"maximum\":1,\"description\":\"Where the knee mappings start, as a fraction of the data range\"},"
                        + "\"hdr_in_range\":{\"type\":\"number\",\"minimum\":0,\"maximum\":1,\"description\":\"How much of the headroom brightens the picture itself (the Colour palette's In range)\"}}"),
                out("{}"), GuiCommands::displaySet, () -> true));

        CommandRegistry.add(new CommandSpec("restoreScaling", "Put zoom, warp and crop back as the session was last loaded or saved, or to their defaults before any (/ on the canvas)", Effect.WRITE,
                object("{}"), out("{\"saved\":{\"type\":\"boolean\",\"description\":\"Whether saved values were used, rather than the defaults\"}}"),
                args -> new JSONObject().put("saved", Commands.restoreScaling()), () -> true));
    }

    // ---- handlers ------------------------------------------------------------------------------

    private static JSONObject playback() {
        ViewState.PlaybackData p = ViewState.playbackData();
        return new JSONObject().put("speed", p.speed()).put("speed_unit", lower(p.speedUnit().name()))
                .put("advance_mode", lower(p.advanceMode() == Player.AdvanceMode.SwingDown ? "swing" : p.advanceMode().name()))
                .put("clock", lower(Player.getClock().name())).put("first_frame", p.firstFrame()).put("last_frame", p.lastFrame())
                .put("playing", Player.isPlaying())
                .put("frames", org.helioviewer.jhv.layers.Layers.getActiveImageLayer() == null ? 0 : Player.getMaximumFrameNumber() + 1);
    }

    private static JSONObject playbackSet(JSONObject args) {
        ViewState.PlaybackData p = ViewState.playbackData();
        ViewState.PlaybackSpeedUnit unit = args.has("speed_unit") ? ViewState.PlaybackSpeedUnit.valueOf(upper(args.getString("speed_unit"))) : p.speedUnit();
        if (args.has("first_frame") && args.has("last_frame") && args.getInt("first_frame") > args.getInt("last_frame"))
            throw new IllegalArgumentException("first_frame is after last_frame");
        if (args.has("speed") || args.has("speed_unit"))
            ViewState.setPlaybackSpeed(args.optInt("speed", p.speed()), unit);
        if (args.has("advance_mode"))
            ViewState.setPlaybackAdvanceMode(switch (args.getString("advance_mode")) {
                case "swing" -> Player.AdvanceMode.Swing;
                case "stop" -> Player.AdvanceMode.Stop;
                default -> Player.AdvanceMode.Loop;
            });
        if (args.has("clock"))
            MoviePanel.getInstance().selectClock(byName(Player.Clock.values(), args.getString("clock")));
        if (args.has("first_frame") || args.has("last_frame"))
            Commands.setPlaybackRange(args.optInt("first_frame", p.firstFrame()), args.optInt("last_frame", p.lastFrame()));
        if (args.has("playing")) {
            if (args.getBoolean("playing"))
                Commands.play();
            else
                Commands.pause();
        }
        return new JSONObject();
    }

    private static JSONObject studyResolutionSweep(JSONObject args) {
        Study study = Study.CURRENT.get();
        if (study == null)
            throw new IllegalArgumentException("No study: start one in the Study Manager first.");
        String why = Sweep.resolutionBlocker(study);
        if (why != null)
            throw new IllegalArgumentException("No resolution sweep: " + why + ".");
        JSONArray a = args.getJSONArray("long_sides");
        List<Integer> sides = new ArrayList<>();
        for (int i = 0; i < a.length(); i++)
            sides.add(a.getInt(i));
        Sweep.setLongSides(study, sides);
        StudyPanel.studyChanged();
        return new JSONObject();
    }

    private static JSONObject recording() {
        ViewState.RecordingData r = ViewState.recordingData();
        MoviePanel panel = MoviePanel.getInstance();
        JSONArray presets = new JSONArray();
        ExportPreset.all().forEach(p -> presets.put(p.name()));
        return new JSONObject().put("mode", modeName(r.mode())).put("aspect", lower(r.aspect().name())).put("long_side", r.longSide())
                .put("format", lower(MoviePanel.storedFormat().name())).put("chroma", lower(MoviePanel.storedChroma().name()))
                .put("depth", lower(MoviePanel.storedDepth().name())).put("all_intra", MoviePanel.isAllIntra())
                .put("include_timelines", MoviePanel.isTimelinesInRecording()).put("bundle_data", org.helioviewer.jhv.movie.ExportBundle.enabled())
                .put("live_changes", CanvasKeys.liveWhileRecording())
                .put("canvas_at_size", org.helioviewer.jhv.opengl.PresentationOutput.OUTPUT.canvasAtRecordingSize())
                .put("show_frame", Display.showPrintableArea).put("preset", panel.selectedPreset()).put("presets", presets)
                .put("recording", ExportMovie.isRecording());
    }

    private static JSONObject recordingSet(JSONObject args) {
        refuseWhileRecording();
        ExportFormat format = args.has("format") ? ExportFormat.valueOf(upper(args.getString("format"))) : null;
        ExportFormat.Chroma chroma = args.has("chroma") ? ExportFormat.Chroma.valueOf(upper(args.getString("chroma"))) : null;
        ExportFormat.Depth depth = args.has("depth") ? ExportFormat.Depth.valueOf(upper(args.getString("depth"))) : null;
        String preset = args.has("preset") ? args.getString("preset") : null;
        if (preset != null && ExportPreset.byName(preset) == null)
            throw new IllegalArgumentException("no export preset '" + preset + "'; recordingGet lists them");
        MoviePanel.getInstance().apply(preset, format, chroma, depth, bool(args, "all_intra"), bool(args, "include_timelines"), bool(args, "bundle_data"),
                bool(args, "canvas_at_size"), bool(args, "live_changes"), bool(args, "show_frame"));
        if (args.has("mode"))
            ViewState.setRecordingMode(switch (args.getString("mode")) {
                case "screenshot" -> ViewState.RecordingMode.SHOT;
                case "unlimited" -> ViewState.RecordingMode.FREE;
                default -> ViewState.RecordingMode.LOOP;
            });
        if (args.has("aspect"))
            ViewState.setRecordingAspect(ViewState.RecordingAspect.valueOf(upper(args.getString("aspect"))));
        if (args.has("long_side"))
            ViewState.setRecordingLongSide(args.getInt("long_side"));
        return new JSONObject();
    }

    private static JSONObject cameraTurn(JSONObject args) {
        refuseKeysWhileRecording();
        double x = -Math.toRadians(args.optDouble("pitch_deg", 0)), y = Math.toRadians(args.optDouble("yaw_deg", 0)), z = Math.toRadians(args.optDouble("roll_deg", 0));
        if (Display.mode.rendersIn3D()) {
            var camera = Display.getCamera();
            if (x != 0)
                camera.rotateAboutScreenAxis(Vec3.XAxis, x);
            if (y != 0)
                camera.rotateAboutScreenAxis(Vec3.YAxis, y);
            if (z != 0)
                camera.rotateAboutScreenAxis(Vec3.ZAxis, z);
        } else if (Display.mode == org.helioviewer.jhv.display.MapMode.ObserverSky)
            Display.steerSkyLook(-y, x); // the sky follows a turn as it follows a drag, so the aim goes the other way
        else
            throw new IllegalStateException("turning needs a 3D projection (orthographic) or Observer Sky; this view is " + lower(Display.mode.name()));
        DisplayController.display();
        return new JSONObject();
    }

    /** The View menu's check items by their labels in MenuBar, each argument ticked as a click would tick it. */
    private static final String[][] VIEW_CHECKS = {{"auto_reset_view", "Reset View for New Layers"}, {"white_background", "Use White Background"},
            {"toolbar", "Show Toolbar"}, {"toolbar_text", "Show Toolbar Text"}, {"status_bar", "Show Status Bar"},
            {"show_clipping", "Show Clipped Pixels"}, {"pixel_density", "Show Pixel Density"}, {"dither", "Dither Colour Banding"}, {"hdr_canvas", "HDR Canvas"}};

    @Nullable
    private static JSONObject simplifiedSet(JSONObject args) {
        for (String how : new String[]{"hide", "show", "reset"}) // all of it checked before any of it is done
            for (Object id : args.optJSONArray(how, new JSONArray()))
                if (!org.helioviewer.jhv.gui.component.MenuModes.canHide(id.toString()))
                    throw new IllegalArgumentException("'" + id + "' cannot be hidden: it is not a command with a menu item or button of its own, or it always stays");
        for (Object id : args.optJSONArray("reset", new JSONArray()))
            org.helioviewer.jhv.gui.InterfaceMode.resetTucked(id.toString());
        for (Object id : args.optJSONArray("hide", new JSONArray()))
            org.helioviewer.jhv.gui.InterfaceMode.setTucked(id.toString(), true);
        for (Object id : args.optJSONArray("show", new JSONArray()))
            org.helioviewer.jhv.gui.InterfaceMode.setTucked(id.toString(), false);
        if (args.has("quiet"))
            org.helioviewer.jhv.gui.InterfaceMode.setQuiet(args.getBoolean("quiet"));
        JSONArray hidden = new JSONArray();
        for (org.helioviewer.jhv.gui.ActionCatalog.Entry e : org.helioviewer.jhv.gui.ActionCatalog.all())
            if (org.helioviewer.jhv.gui.InterfaceMode.tucks(e.id()))
                hidden.put(e.id());
        return new JSONObject().put("hidden", hidden).put("quiet", org.helioviewer.jhv.gui.InterfaceMode.quiet());
    }

    private static JSONObject displaySet(JSONObject args) {
        Object brightness = args.opt("hdr_brightness");
        if (brightness != null && !"auto".equals(brightness) && !(brightness instanceof Number n && n.doubleValue() >= 1))
            throw new IllegalArgumentException("hdr_brightness must be a factor of at least 1, or \"auto\"");
        for (String[] c : VIEW_CHECKS) {
            if (!args.has(c[0]))
                continue;
            if (!(org.helioviewer.jhv.gui.component.MenuModes.item(c[1]) instanceof javax.swing.JCheckBoxMenuItem item)) // wherever the interface mode keeps it
                throw new IllegalStateException("the View menu item for " + c[0] + " is not there");
            item.setSelected(args.getBoolean(c[0])); // its item listener does what a click does
        }
        if (brightness != null)
            org.helioviewer.jhv.display.HdrGain.setSetting("auto".equals(brightness) ? "auto" : String.valueOf(((Number) brightness).doubleValue()));
        if (args.has("hdr_mapping"))
            org.helioviewer.jhv.display.HdrGain.setMode(byName(org.helioviewer.jhv.display.HdrGain.Mode.values(), args.getString("hdr_mapping")));
        if (args.has("hdr_knee"))
            org.helioviewer.jhv.display.HdrGain.setKnee(args.getDouble("hdr_knee"));
        if (args.has("hdr_in_range"))
            org.helioviewer.jhv.display.HdrGain.setInRange(args.getDouble("hdr_in_range"));
        DisplayController.display();
        return new JSONObject();
    }

    // ---- small helpers -------------------------------------------------------------------------

    /** The pane is disabled while a recording runs; so are these. */
    private static void refuseWhileRecording() {
        if (ExportMovie.isRecording())
            throw new IllegalStateException("a recording is in progress; stop it first (recordStop)");
    }

    /** The canvas keys are off while recording unless Record live changes is on; so are the commands that do what they do. */
    private static void refuseKeysWhileRecording() {
        if (ExportMovie.isRecording() && !CanvasKeys.liveWhileRecording())
            throw new IllegalStateException("the view is locked while recording (Record live changes is off)");
    }

    static String modeName(ViewState.RecordingMode m) {
        return switch (m) {
            case LOOP -> "one_loop";
            case SHOT -> "screenshot";
            case FREE -> "unlimited";
        };
    }

    private static <E extends Enum<E>> E byName(E[] values, String name) {
        for (E v : values)
            if (lower(v.name()).equals(name))
                return v;
        throw new IllegalArgumentException("'" + name + "' is not one of " + names(values));
    }

    @Nullable
    private static Boolean bool(JSONObject args, String key) {
        return args.has(key) ? args.getBoolean(key) : null;
    }

    private static String names(Enum<?>[] values) {
        JSONArray a = new JSONArray();
        for (Enum<?> v : values)
            a.put(lower(v.name()));
        return a.toString();
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }

    private static String upper(String s) {
        return s.toUpperCase(Locale.ROOT);
    }

    private static JSONObject out(String properties) {
        return new JSONObject().put("type", "object").put("properties", new JSONObject(properties));
    }

    private GuiCommands() {}
}
