package org.helioviewer.jhv.gui.registry;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import javax.swing.Action;

import org.helioviewer.jhv.display.interaction.CanvasKeys;
import org.helioviewer.jhv.gui.ActionCatalog;
import org.helioviewer.jhv.io.api.LocalApi;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * GUI to API parity: everything a person can do from the GUI is something a program can do too, in
 * all three places a program reaches Studio:
 * <ol>
 * <li>the command registry ({@link CommandRegistry}, which takes in every {@link ActionCatalog} entry);</li>
 * <li>the local JSON-RPC API ({@code commands.list} and {@code commands.invoke} at /rpc, {@link LocalApi});</li>
 * <li>the MCP server ({@code heliofits-mcp} in pyHelioFITS), whose tools are exactly {@code studio_<id>}
 * for each tool {@code commands.list} answers, the {@code ui} ones only with {@code --include-ui}.</li>
 * </ol>
 *
 * <p>The GUI side is derived from the code, never from a list kept by hand:
 * <ul>
 * <li>every control site in src/: a listener put on a component ({@code addActionListener},
 * {@code addItemListener}, {@code addChangeListener}, {@code addListSelectionListener},
 * {@code addDocumentListener}, {@code addKeyListener}, {@code addMouseListener}), a row of segmented
 * buttons ({@code new Segmented<>(}), a key put in an input map, and every {@code AbstractAction} subclass;</li>
 * <li>every canvas key ({@link CanvasKeys#ALL}, by reflection).</li>
 * </ul>
 * A site is covered when it hands over a catalogued action (found by reflection over ActionCatalog), or
 * carries a marker on its line or the line above: {@code // api: <id>} or {@code // api: <id>.<argument>}
 * naming a registered command (and, with the dot, an argument of its input schema) that does what the
 * control does, several separated by commas; or {@code // api: none: <why>} for a listener that is not a
 * user action (a timer, a hover highlight, a redraw). Every marker is checked: a named command or
 * argument that does not exist fails.
 *
 * <p>{@link #BACKLOG} is the honest remainder: per file, how many control sites are still not
 * reachable from the API. It is printed on every run, and it ratchets: a file with more unmarked sites
 * than its entry fails (a new control with no command), and one with fewer fails until the entry is
 * lowered (so the list never claims gaps that were closed). The check is green only because of it.
 */
public final class GuiApiParityCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    /** A place where the GUI hands the person a control. */
    static final Pattern SITE = Pattern.compile("\\badd(Action|Item|Change|ListSelection|Document|Key|Mouse)Listener\\("
            + "|new Segmented<>\\(|\\bclass (\\w+) extends AbstractAction\\b|getInputMap\\([^)]*\\)\\.put\\(");
    static final Pattern MARK = Pattern.compile("//\\s*api:\\s*(.+?)\\s*(?://.*)?$"); // a later // starts a plain comment
    static final Pattern NEW_ACTION = Pattern.compile("addActionListener\\(\\s*new (?:\\w+\\.)*(\\w+)\\(");
    static final Pattern ACTIONS_FIELD = Pattern.compile("addActionListener\\(\\s*Actions\\.(\\w+)\\s*\\)");

    /** Each canvas key (CanvasKeys.ALL id) to the command, or command.argument, that does the same. */
    static final Map<String, String> CANVAS_KEYS = Map.ofEntries(
            Map.entry("canvasPitchUp", "cameraTurn.pitch_deg"), Map.entry("canvasPitchDown", "cameraTurn.pitch_deg"),
            Map.entry("canvasYawLeft", "cameraTurn.yaw_deg"), Map.entry("canvasYawRight", "cameraTurn.yaw_deg"),
            Map.entry("canvasRollLeft", "cameraTurn.roll_deg"), Map.entry("canvasRollRight", "cameraTurn.roll_deg"),
            Map.entry("canvasZoomIn", "zoomIn"), Map.entry("canvasZoomOut", "zoomOut"),
            Map.entry("canvasWarpWeaker", "viewSet.warp_lambda"), Map.entry("canvasWarpStronger", "viewSet.warp_lambda"),
            Map.entry("canvasCropTighter", "viewSet.crop_rsun"), Map.entry("canvasCropLooser", "viewSet.crop_rsun"),
            Map.entry("canvasToggleTool", "toolSet.tool"), Map.entry("canvasResetView", "resetCamera"),
            Map.entry("canvasResetScaling", "restoreScaling"), Map.entry("canvasToggleGrid", "toggleGrid"),
            Map.entry("canvasToggle3D", "viewSet.render_3d"),
            Map.entry("canvasProjection1", "viewSet.projection"), Map.entry("canvasProjection2", "viewSet.projection"),
            Map.entry("canvasProjection3", "viewSet.projection"), Map.entry("canvasProjection4", "viewSet.projection"),
            Map.entry("canvasProjection5", "viewSet.projection"),
            Map.entry("canvasTrimStart", "trimStart"), Map.entry("canvasTrimEnd", "trimEnd"),
            Map.entry("canvasFirstFrame", "firstFrame"), Map.entry("canvasLastFrame", "lastFrame"),
            Map.entry("canvasFasterPlayback", "playbackSet.speed"), Map.entry("canvasSlowerPlayback", "playbackSet.speed"));

    /**
     * What Gilly named on 2026-12-05, held by name so it cannot drift: movie export as loop or swing
     * (forward then reverse), one pass or repeat until stopped, and its rate, size and format; the
     * playback modes; a way to stop an open-ended recording.
     */
    static final List<String> REQUIRED = List.of("exportMovie.output", "exportMovie.repeat", "exportMovie.fps", "exportMovie.long_side",
            "exportMovie.aspect", "recordingSet.format", "recordingSet.mode", "playbackSet.advance_mode", "playbackSet.speed", "recordStop");

    /**
     * The control sites not yet reachable from the API, per file under src/. Not a hand-kept list of
     * controls: the check counts the sites, this only records how many are still open. Lower an entry
     * when a gap closes (the check says to); never raise one to let a new control in, give it a command.
     */
    static final Map<String, Integer> BACKLOG = Map.ofEntries(
            Map.entry("org/helioviewer/jhv/app/CliExport.java", 1),
            Map.entry("org/helioviewer/jhv/app/JHVUncaughtExceptionHandler.java", 1),
            Map.entry("org/helioviewer/jhv/app/update/UpdateInstaller.java", 1),
            Map.entry("org/helioviewer/jhv/display/CMETracker.java", 1),
            Map.entry("org/helioviewer/jhv/event/filter/FilterDialog.java", 1),
            Map.entry("org/helioviewer/jhv/event/filter/FilterPanel.java", 1),
            Map.entry("org/helioviewer/jhv/event/filter/FilterPanelFactory.java", 2),
            Map.entry("org/helioviewer/jhv/event/info/CactusTrackPanel.java", 7),
            Map.entry("org/helioviewer/jhv/event/info/CometTrackPanel.java", 8),
            Map.entry("org/helioviewer/jhv/event/info/EventDescriptionPanel.java", 1),
            Map.entry("org/helioviewer/jhv/event/info/ParameterTablePanel.java", 1),
            Map.entry("org/helioviewer/jhv/event/info/SWEKEventInformationDialog.java", 3),
            Map.entry("org/helioviewer/jhv/gui/Actions.java", 1),
            Map.entry("org/helioviewer/jhv/gui/DisplayScale.java", 5),
            Map.entry("org/helioviewer/jhv/gui/MainFrame.java", 14),
            Map.entry("org/helioviewer/jhv/gui/Shuttle.java", 1),
            Map.entry("org/helioviewer/jhv/gui/component/AchievedRateReadout.java", 1),
            Map.entry("org/helioviewer/jhv/gui/component/AnnotationPaletteContent.java", 3),
            Map.entry("org/helioviewer/jhv/gui/component/CadencePanel.java", 4),
            Map.entry("org/helioviewer/jhv/gui/component/CameraPaletteContent.java", 1),
            Map.entry("org/helioviewer/jhv/gui/component/CollapsiblePane.java", 2),
            Map.entry("org/helioviewer/jhv/gui/component/ColourPaletteContent.java", 6),
            Map.entry("org/helioviewer/jhv/gui/component/ComparePaletteContent.java", 14),
            Map.entry("org/helioviewer/jhv/gui/component/Dosido.java", 1),
            Map.entry("org/helioviewer/jhv/gui/component/GridPaletteContent.java", 1),
            Map.entry("org/helioviewer/jhv/gui/component/HoldRepeat.java", 1),
            Map.entry("org/helioviewer/jhv/gui/component/IdentifyPalette.java", 2),
            Map.entry("org/helioviewer/jhv/gui/component/ImageLayersPane.java", 1),
            Map.entry("org/helioviewer/jhv/gui/component/JHVRangeSlider.java", 1),
            Map.entry("org/helioviewer/jhv/gui/component/JHVSlider.java", 5),
            Map.entry("org/helioviewer/jhv/gui/component/JobQueuePanel.java", 10),
            Map.entry("org/helioviewer/jhv/gui/component/LeftSidebar.java", 4),
            Map.entry("org/helioviewer/jhv/gui/component/MainContentPanel.java", 2),
            Map.entry("org/helioviewer/jhv/gui/component/MenuBar.java", 11),
            Map.entry("org/helioviewer/jhv/gui/component/ModelPreview.java", 1),
            Map.entry("org/helioviewer/jhv/gui/component/Palette.java", 7),
            Map.entry("org/helioviewer/jhv/gui/component/PanelLock.java", 3),
            Map.entry("org/helioviewer/jhv/gui/component/PizzaPaletteContent.java", 26),
            Map.entry("org/helioviewer/jhv/gui/component/ProjectionPaletteContent.java", 9),
            Map.entry("org/helioviewer/jhv/gui/component/RightSidebar.java", 8),
            Map.entry("org/helioviewer/jhv/gui/component/SamplingPanel.java", 3),
            Map.entry("org/helioviewer/jhv/gui/component/SequencePaletteContent.java", 1),
            Map.entry("org/helioviewer/jhv/gui/component/SplitButton.java", 4),
            Map.entry("org/helioviewer/jhv/gui/component/StudyPanel.java", 18),
            Map.entry("org/helioviewer/jhv/gui/component/StudyRowEditor.java", 1),
            Map.entry("org/helioviewer/jhv/gui/component/TimeSlider.java", 7),
            Map.entry("org/helioviewer/jhv/gui/component/ToolBar.java", 2),
            Map.entry("org/helioviewer/jhv/gui/component/ToolbarEditor.java", 3),
            Map.entry("org/helioviewer/jhv/gui/component/VsoSelectorPanel.java", 1),
            Map.entry("org/helioviewer/jhv/gui/dialog/ActivityWindow.java", 8),
            Map.entry("org/helioviewer/jhv/gui/dialog/AspiicsDialog.java", 11),
            Map.entry("org/helioviewer/jhv/gui/dialog/CacheDialog.java", 5),
            Map.entry("org/helioviewer/jhv/gui/dialog/ExportRecordDialog.java", 2),
            Map.entry("org/helioviewer/jhv/gui/dialog/ExportReplayWindow.java", 1),
            Map.entry("org/helioviewer/jhv/gui/dialog/FeedbackDialog.java", 11),
            Map.entry("org/helioviewer/jhv/gui/dialog/FitsLibrarySettings.java", 6),
            Map.entry("org/helioviewer/jhv/gui/dialog/FitsLibraryTab.java", 5),
            Map.entry("org/helioviewer/jhv/gui/dialog/IdentifyTab.java", 5),
            Map.entry("org/helioviewer/jhv/gui/dialog/ImageDialog.java", 4),
            Map.entry("org/helioviewer/jhv/gui/dialog/KeybindingsPanel.java", 3),
            Map.entry("org/helioviewer/jhv/gui/dialog/LibraryTools.java", 2),
            Map.entry("org/helioviewer/jhv/gui/dialog/LoadGuardDialog.java", 6),
            Map.entry("org/helioviewer/jhv/gui/dialog/LogDialog.java", 1),
            Map.entry("org/helioviewer/jhv/gui/dialog/LogWindow.java", 4),
            Map.entry("org/helioviewer/jhv/gui/dialog/MetaDataDialog.java", 1),
            Map.entry("org/helioviewer/jhv/gui/dialog/MlsoDialog.java", 6),
            Map.entry("org/helioviewer/jhv/gui/dialog/ModelManager.java", 1),
            Map.entry("org/helioviewer/jhv/gui/dialog/PunchDialog.java", 6),
            Map.entry("org/helioviewer/jhv/gui/dialog/SettingsDialog.java", 40),
            Map.entry("org/helioviewer/jhv/gui/dialog/ShortcutsOverlay.java", 5),
            Map.entry("org/helioviewer/jhv/gui/dialog/SoarDialog.java", 8),
            Map.entry("org/helioviewer/jhv/gui/dialog/StorageTab.java", 7),
            Map.entry("org/helioviewer/jhv/gui/dialog/SynopticDialog.java", 9),
            Map.entry("org/helioviewer/jhv/gui/dialog/TemplateChooser.java", 4),
            Map.entry("org/helioviewer/jhv/gui/dialog/TemplateManager.java", 12),
            Map.entry("org/helioviewer/jhv/gui/dialog/ThemeDialog.java", 7),
            Map.entry("org/helioviewer/jhv/gui/dialog/TimelineManager.java", 4),
            Map.entry("org/helioviewer/jhv/gui/dialog/TipOfTheDay.java", 8),
            Map.entry("org/helioviewer/jhv/gui/dialog/UpdateAvailableDialog.java", 3),
            Map.entry("org/helioviewer/jhv/gui/dialog/WelcomeDialog.java", 16),
            Map.entry("org/helioviewer/jhv/gui/registry/DataCommands.java", 1),
            Map.entry("org/helioviewer/jhv/gui/registry/TrackCommands.java", 1),
            Map.entry("org/helioviewer/jhv/gui/search/CommandPalette.java", 3),
            Map.entry("org/helioviewer/jhv/gui/search/Spotlight.java", 1),
            Map.entry("org/helioviewer/jhv/gui/search/Tour.java", 1),
            Map.entry("org/helioviewer/jhv/gui/status/ActivityLightsPanel.java", 1),
            Map.entry("org/helioviewer/jhv/gui/status/ActivityPopover.java", 1),
            Map.entry("org/helioviewer/jhv/gui/status/ActivityStatusPanel.java", 1),
            Map.entry("org/helioviewer/jhv/gui/status/DriverChip.java", 1),
            Map.entry("org/helioviewer/jhv/gui/time/CalendarPicker.java", 9),
            Map.entry("org/helioviewer/jhv/gui/time/CarringtonPicker.java", 3),
            Map.entry("org/helioviewer/jhv/gui/time/TimeField.java", 2),
            Map.entry("org/helioviewer/jhv/gui/time/TimeSelectorPanel.java", 7),
            Map.entry("org/helioviewer/jhv/io/DataSourcesTree.java", 1),
            Map.entry("org/helioviewer/jhv/layers/filters/BackgroundPanel.java", 7), // the movie-background build button and its statistic spinner: no layerBackgroundBuild command yet
            Map.entry("org/helioviewer/jhv/layers/filters/ChannelMixerPanel.java", 3),
            Map.entry("org/helioviewer/jhv/layers/filters/ContrastPanel.java", 1),
            Map.entry("org/helioviewer/jhv/layers/filters/DifferencePanel.java", 2), // the Running delay spinner joins the mode radios: no command sets a difference mode yet
            Map.entry("org/helioviewer/jhv/layers/filters/ImageFilterPanel.java", 13),
            Map.entry("org/helioviewer/jhv/layers/filters/LUTPanel.java", 3),
            Map.entry("org/helioviewer/jhv/layers/filters/PlanePanel.java", 1),
            Map.entry("org/helioviewer/jhv/layers/filters/RangeSliderFilterPanel.java", 3),
            Map.entry("org/helioviewer/jhv/layers/filters/SequencePanel.java", 13), // the temporal statistic card; the same filter is set through the sequence JSON command
            Map.entry("org/helioviewer/jhv/layers/filters/SliderFilterPanel.java", 1),
            Map.entry("org/helioviewer/jhv/layers/fov/FOVTreePane.java", 9),
            Map.entry("org/helioviewer/jhv/layers/selector/CometLayerOptions.java", 8),
            Map.entry("org/helioviewer/jhv/layers/selector/ConnectionLayerOptions.java", 4),
            Map.entry("org/helioviewer/jhv/layers/selector/GridLayerOptions.java", 13),
            Map.entry("org/helioviewer/jhv/layers/selector/ImageLayerManagePanel.java", 10),
            Map.entry("org/helioviewer/jhv/layers/selector/LayerOptionSections.java", 1),
            Map.entry("org/helioviewer/jhv/layers/selector/LayerSection.java", 1),
            Map.entry("org/helioviewer/jhv/layers/selector/LayersPanel.java", 3),
            Map.entry("org/helioviewer/jhv/layers/selector/LayersSectionPanel.java", 1),
            Map.entry("org/helioviewer/jhv/layers/selector/MiniviewLayerOptions.java", 1),
            Map.entry("org/helioviewer/jhv/layers/selector/ModelLayerOptions.java", 13),
            Map.entry("org/helioviewer/jhv/layers/selector/PalettePointer.java", 1),
            Map.entry("org/helioviewer/jhv/layers/selector/SceneSizePanel.java", 4),
            Map.entry("org/helioviewer/jhv/layers/selector/SequencePointer.java", 1),
            Map.entry("org/helioviewer/jhv/layers/selector/SpaceObjectContainerPanel.java", 1),
            Map.entry("org/helioviewer/jhv/layers/selector/StarLayerOptions.java", 7),
            Map.entry("org/helioviewer/jhv/layers/selector/TimestampLayerOptions.java", 8),
            Map.entry("org/helioviewer/jhv/layers/selector/TurntableOptions.java", 3),
            Map.entry("org/helioviewer/jhv/layers/selector/ViewpointLayerOptionsExpertPanel.java", 5),
            Map.entry("org/helioviewer/jhv/layers/selector/ViewpointLayerOptionsPanel.java", 5),
            Map.entry("org/helioviewer/jhv/plugins/pfss/PfssLayerOptions.java", 4),
            Map.entry("org/helioviewer/jhv/plugins/pointcloud/PointCloudOptions.java", 12),
            Map.entry("org/helioviewer/jhv/plugins/swek/SWEKLayerOptionsPanel.java", 4),
            Map.entry("org/helioviewer/jhv/plugins/swek/SWEKTreePane.java", 4),
            Map.entry("org/helioviewer/jhv/timelines/AutomationTimelineLayer.java", 3),
            Map.entry("org/helioviewer/jhv/timelines/BodiesTimelineLayer.java", 1),
            Map.entry("org/helioviewer/jhv/timelines/band/BandLevelsDialog.java", 4),
            Map.entry("org/helioviewer/jhv/timelines/band/BandOptions.java", 10),
            Map.entry("org/helioviewer/jhv/timelines/chart/ChartDrawGraphPane.java", 7),
            Map.entry("org/helioviewer/jhv/timelines/chart/ChartDrawIntervalPane.java", 1),
            Map.entry("org/helioviewer/jhv/timelines/draw/DrawControllerOptions.java", 7),
            Map.entry("org/helioviewer/jhv/timelines/gui/TimelineDialog.java", 1),
            Map.entry("org/helioviewer/jhv/timelines/gui/TimelinePanel.java", 6),
            Map.entry("org/helioviewer/jhv/timelines/radio/RadioData.java", 2),
            Map.entry("org/helioviewer/jhv/view/uri/FITSSettings.java", 6));

    public static void main(String[] args) throws Exception {
        System.setProperty("user.home", Files.createTempDirectory("hfs-parity").toString());
        org.helioviewer.jhv.app.Platform.init();
        org.helioviewer.jhv.io.Directories.createCacheDirs();
        org.helioviewer.jhv.app.AppInit.loadSpice();

        // 1. The registry
        Map<String, CommandSpec> commands = new TreeMap<>();
        for (CommandSpec c : CommandRegistry.all())
            commands.put(c.id(), c);
        Set<String> missingFromRegistry = new LinkedHashSet<>();
        for (ActionCatalog.Entry e : ActionCatalog.all())
            if (!commands.containsKey(e.id()))
                missingFromRegistry.add(e.id());
        expect("registry: every catalogued action is a command" + (missingFromRegistry.isEmpty() ? "" : ", missing " + missingFromRegistry),
                missingFromRegistry.isEmpty());

        // 2. The local API answers the registry, every command of it
        JSONObject listed = LocalApi.handle(new JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "commands.list"));
        JSONArray tools = listed.getJSONObject("result").getJSONArray("tools");
        Set<String> apiIds = new LinkedHashSet<>();
        for (int i = 0; i < tools.length(); i++)
            apiIds.add(tools.getJSONObject(i).getString("name"));
        expect("api: commands.list names every registered command (" + apiIds.size() + " of " + commands.size() + ")",
                apiIds.equals(commands.keySet()));

        // 3. MCP: heliofits-mcp turns each listed tool into studio_<name> with its inputSchema; check that each can be one
        Pattern mcpName = Pattern.compile("[A-Za-z0-9_-]{1,64}");
        Set<String> badMcp = new LinkedHashSet<>();
        int uiOnly = 0;
        for (int i = 0; i < tools.length(); i++) {
            JSONObject t = tools.getJSONObject(i);
            if (!mcpName.matcher("studio_" + t.getString("name")).matches() || !"object".equals(t.getJSONObject("inputSchema").optString("type"))
                    || !t.has("annotations") || !t.has("x-effect"))
                badMcp.add(t.getString("name"));
            if ("ui".equals(t.optString("x-effect")))
                uiOnly++;
        }
        expect("mcp: every listed command is a valid MCP tool (studio_<id>, an object inputSchema, annotations)" + (badMcp.isEmpty() ? "" : ", not " + badMcp),
                badMcp.isEmpty());
        System.out.println("  note " + uiOnly + " of " + tools.length() + " commands are ui (they only open a window); heliofits-mcp lists them with --include-ui");
        Path bundled = Path.of("docs/commands.json");
        Set<String> docIds = new LinkedHashSet<>();
        if (Files.isRegularFile(bundled)) {
            JSONArray dt = new JSONObject(Files.readString(bundled)).getJSONArray("tools");
            for (int i = 0; i < dt.length(); i++)
                docIds.add(dt.getJSONObject(i).getString("name"));
        }
        expect("mcp: docs/commands.json (the list heliofits-mcp bundles for when Studio is not running) names every command",
                docIds.equals(commands.keySet()));

        // 4. What Gilly named
        for (String r : REQUIRED)
            expect("named: " + r, resolves(commands, r));

        // 5. Canvas keys, by reflection
        for (CanvasKeys.Cmd c : CanvasKeys.ALL) {
            String to = CANVAS_KEYS.get(c.id());
            expect("canvas key " + c.id() + " (" + c.title() + ") -> " + to, to != null && resolves(commands, to));
        }

        // 6. Every control site in src/
        Set<String> cataloguedClasses = new HashSet<>(ActionCatalog.PER_USE);
        Set<Object> cataloguedActions = new HashSet<>();
        for (ActionCatalog.Entry e : ActionCatalog.all()) {
            cataloguedActions.add(e.action());
            if (!e.action().getClass().getSimpleName().isEmpty())
                cataloguedClasses.add(e.action().getClass().getSimpleName());
        }
        Set<String> cataloguedFields = new HashSet<>();
        for (Field f : org.helioviewer.jhv.gui.Actions.class.getFields())
            if (Modifier.isStatic(f.getModifiers()) && Action.class.isAssignableFrom(f.getType()) && cataloguedActions.contains(f.get(null)))
                cataloguedFields.add(f.getName());

        Map<String, Integer> open = new TreeMap<>();
        List<String> badMarks = new ArrayList<>();
        int sites = 0, marked = 0, none = 0, auto = 0;
        List<Path> files;
        try (Stream<Path> walk = Files.walk(Path.of("src"))) {
            files = walk.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
        for (Path file : files) {
            List<String> lines = Files.readAllLines(file);
            String rel = Path.of("src").relativize(file).toString().replace('\\', '/');
            boolean inBlock = false; // inside /* ... */: commented-out code is no control
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i), t = line.strip();
                if (inBlock) {
                    inBlock = !t.contains("*/");
                    continue;
                }
                if (t.startsWith("/*") && !t.contains("*/")) {
                    inBlock = true;
                    continue;
                }
                if (t.startsWith("//") || t.startsWith("*"))
                    continue;
                Matcher site = SITE.matcher(line);
                if (!site.find())
                    continue;
                sites++;
                String mark = mark(line);
                if (mark == null && i > 0 && lines.get(i - 1).strip().startsWith("//"))
                    mark = mark(lines.get(i - 1));
                if (mark != null) {
                    if (mark.startsWith("none:") && mark.length() > 6) {
                        none++;
                        continue;
                    }
                    boolean all = true;
                    for (String id : mark.split(","))
                        if (!resolves(commands, id.strip())) {
                            all = false;
                            badMarks.add(rel + ":" + (i + 1) + " names '" + id.strip() + "'");
                        }
                    if (all) {
                        marked++;
                        continue;
                    }
                }
                Matcher na = NEW_ACTION.matcher(line), af = ACTIONS_FIELD.matcher(line);
                if ((site.group(2) != null && cataloguedClasses.contains(site.group(2)))
                        || (na.find() && cataloguedClasses.contains(na.group(1))) || (af.find() && cataloguedFields.contains(af.group(1)))) {
                    auto++;
                    continue;
                }
                open.merge(rel, 1, Integer::sum);
            }
        }
        expect("every api marker names a registered command (and argument)" + (badMarks.isEmpty() ? "" : ": " + badMarks), badMarks.isEmpty());

        int backlogTotal = 0;
        List<String> over = new ArrayList<>(), under = new ArrayList<>();
        Set<String> keys = new LinkedHashSet<>(open.keySet());
        BACKLOG.keySet().stream().filter(k -> !k.isEmpty()).sorted().forEach(keys::add);
        for (String f : keys) {
            int now = open.getOrDefault(f, 0), allowed = BACKLOG.getOrDefault(f, 0);
            backlogTotal += allowed;
            if (now > allowed)
                over.add(f + " has " + now + " (backlog " + allowed + ")");
            else if (now < allowed)
                under.add(f + ": lower BACKLOG to " + now);
        }
        int openTotal = open.values().stream().mapToInt(Integer::intValue).sum();
        System.out.println("  note " + sites + " control sites: " + auto + " hand over a catalogued action, " + marked + " name a command, "
                + none + " are marked not a user action, " + openTotal + " are not reachable from the API");
        expect("no control site without a command beyond the backlog" + (over.isEmpty() ? "" : ":\n         " + String.join("\n         ", over)), over.isEmpty());
        expect("the backlog claims no gap that is closed" + (under.isEmpty() ? "" : ":\n         " + String.join("\n         ", under)), under.isEmpty());
        System.out.println("  BACKLOG: " + backlogTotal + " control sites in " + BACKLOG.values().stream().filter(v -> v > 0).count()
                + " files are not yet reachable from the API; this check passes only because they are listed in GuiApiParityCheck.BACKLOG:");
        BACKLOG.entrySet().stream().filter(e -> e.getValue() > 0).sorted(Map.Entry.comparingByKey())
                .forEach(e -> System.out.println("    " + e.getValue() + "  " + e.getKey()));

        System.out.println(failures == 0 ? "GuiApiParityCheck: all ok" : "GuiApiParityCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static String mark(String line) {
        Matcher m = MARK.matcher(line);
        return m.find() ? m.group(1) : null;
    }

    /** Whether "id" is a command, or "id.argument" a command whose input schema has that argument. */
    static boolean resolves(Map<String, CommandSpec> commands, String ref) {
        int dot = ref.indexOf('.');
        CommandSpec c = commands.get(dot < 0 ? ref : ref.substring(0, dot));
        if (c == null)
            return false;
        if (dot < 0)
            return true;
        JSONObject props = c.input().optJSONObject("properties");
        return props != null && props.has(ref.substring(dot + 1));
    }

    private GuiApiParityCheck() {}
}
