package org.helioviewer.jhv.gui;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.annotation.Nullable;

import org.helioviewer.jhv.app.Log;
import org.helioviewer.jhv.app.Settings;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * How much of the interface is on screen: Simplified or Advanced, and whether beta features show.
 *
 * <p>Two switches that do not touch each other. Simplified tucks the least-used controls away, each
 * one click from where it was; Advanced shows everything where it has always been. Beta Features
 * decides whether unfinished features show at all, in either.
 *
 * <p>Presentation only. Nothing here changes what a command, a saved scene or an API call does, and
 * nothing here rewrites the person's layout: switching back finds every panel, fold and button as it
 * was. A control that has been changed from its usual state is never tucked away, whoever changed it
 * (a click, a scene, a script), because a picture must not depend on a setting nobody can see.
 *
 * <p>What is tucked away is data, resources/data/interface-mode.json, and the person's own choice over
 * it: one setting per command, {@code hide.<command id>}, ticked in Settings > Keybindings. Only their
 * changes are stored, so the list of a later version still applies to everything they never touched.
 * docs/interface-modes.md has the reasons.
 */
public final class InterfaceMode {

    static final String KEY = "ui.interfaceMode";
    static final String BETA = "ui.betaFeatures";
    /** What the person opened themselves in Simplified, so it is there next time: '|' between ids. */
    static final String KEPT = "ui.simplifiedKeeps";
    /** Whether the rows and menus that lead to what is tucked away go too. */
    static final String QUIET = "ui.simplifiedQuiet";
    /** The person's own choice for one command: empty follows the shipped list. Values: {@link #choice}. */
    public static final String HIDE_PREFIX = "hide.";
    private static final String SIMPLIFIED = "simplified";
    private static final String ADVANCED = "advanced";

    /** One menu item to move, and the state it has when nobody has changed it (null: it has none). */
    public record MenuEntry(String item, @Nullable Object usual) {}

    /** One beta feature: {@code id} is its control's component name, or its command's id when it is a menu item; {@code panel} where that lives. */
    public record Beta(String id, String title, String panel, String about) {}

    /** The settings of one "+ N more settings" group, as the documents and the search name them. */
    public record Rows(String panel, List<String> rows) {}

    /**
     * The ways back to everything else: always on screen, whatever is stored. Hiding the switch that
     * brings a control back would be a one-way door.
     */
    private static final Set<String> ALWAYS = Set.of("simplifiedInterface", "betaFeatures", "quietInterface", "hiddenControls",
            "keybindingsManager", "searchControls");

    /** Toolbar buttons whose command has a name of its own: the button and the command are one thing to hide. */
    private static final Map<String, String> TOOL_COMMANDS = Map.ofEntries(Map.entry("track", "toggleTracking"),
            Map.entry("diffRotation", "toggleDiffRotation"), Map.entry("corona", "toggleCorona"), Map.entry("multiview", "toggleMultiview"),
            Map.entry("timelines", "toggleTimeline"), Map.entry("sidebarLeft", "toggleLeftSidebar"), Map.entry("sidebarRight", "toggleRightSidebar"),
            Map.entry("projection", "showProjection"), Map.entry("trackCme", "showTrackCme"), Map.entry("sequence", "showFilters"));

    /** What the person chose for one command: whether it is tucked away, and the state its switch had then (null: it has none). */
    private record Choice(boolean hide, @Nullable Boolean usual) {}

    private record Data(boolean read, Map<String, List<MenuEntry>> menus, Set<String> tools, Set<String> panels, Map<String, Rows> rows, List<Beta> beta) {}

    private static final Data DATA = read();
    private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    /** Opened by something other than the person: a tour, a search, a toolbar button. Not remembered. */
    private static final Set<String> brought = Collections.synchronizedSet(new HashSet<>());

    private static Data read() {
        Map<String, List<MenuEntry>> menus = new LinkedHashMap<>();
        Set<String> tools = new LinkedHashSet<>();
        Set<String> panels = new LinkedHashSet<>();
        Map<String, Rows> rows = new LinkedHashMap<>();
        List<Beta> beta = new ArrayList<>();
        try (InputStream in = InterfaceMode.class.getResourceAsStream("/data/interface-mode.json")) {
            if (in == null)
                throw new IOException("missing");
            JSONObject jo = new JSONObject(new JSONTokener(in));
            JSONObject jm = jo.getJSONObject("menus");
            for (String menu : jm.keySet()) {
                List<MenuEntry> items = new ArrayList<>();
                for (Object o : jm.getJSONArray(menu))
                    items.add(o instanceof JSONObject e ? new MenuEntry(e.getString("item"), e.get("usual")) : new MenuEntry(o.toString(), null));
                menus.put(menu, List.copyOf(items));
            }
            strings(jo.getJSONArray("tools"), tools);
            strings(jo.getJSONArray("panels"), panels);
            JSONObject jr = jo.getJSONObject("rows");
            for (String id : jr.keySet()) {
                List<String> names = new ArrayList<>();
                strings(jr.getJSONObject(id).getJSONArray("rows"), names);
                rows.put(id, new Rows(jr.getJSONObject(id).getString("panel"), List.copyOf(names)));
            }
            for (Object o : jo.getJSONArray("beta"))
                if (o instanceof JSONObject b)
                    beta.add(new Beta(b.getString("id"), b.getString("title"), b.getString("panel"), b.getString("about")));
        } catch (IOException | org.json.JSONException e) {
            Log.warn("interface-mode.json could not be read: every control stays on screen", e);
            return new Data(false, Map.of(), Set.of(), Set.of(), Map.of(), List.of()); // never half a list
        }
        return new Data(true, menus, tools, panels, rows, beta);
    }

    private static void strings(JSONArray from, java.util.Collection<String> to) {
        for (Object o : from)
            to.add(o.toString());
    }

    // ---- the two switches ----------------------------------------------------------------------

    public static boolean simplified() {
        return DATA.read && SIMPLIFIED.equals(Settings.getProperty(KEY)); // unset is Advanced: nothing moves under anyone
    }

    public static void setSimplified(boolean on) {
        if (on == simplified())
            return;
        Settings.setProperty(KEY, on ? SIMPLIFIED : ADVANCED);
        brought.clear();
        changed();
    }

    public static boolean beta() {
        return Boolean.parseBoolean(Settings.getProperty(BETA));
    }

    public static void setBeta(boolean on) {
        if (on == beta())
            return;
        Settings.setProperty(BETA, Boolean.toString(on));
        changed();
    }

    /** Whether Simplified leaves out the ways to what it tucks away as well: the + rows, the Advanced menus, the buttons in More. */
    public static boolean quiet() {
        return Boolean.parseBoolean(Settings.getProperty(QUIET));
    }

    public static void setQuiet(boolean on) {
        if (on == quiet())
            return;
        Settings.setProperty(QUIET, Boolean.toString(on));
        changed();
    }

    /** Quiet and Simplified: nothing on screen leads to what is tucked away but the footer, the search and the Keybindings Manager. */
    public static boolean silent() {
        return simplified() && quiet();
    }

    /**
     * A new installation starts Simplified; one that has settings already stays as it is. Called once
     * at startup, right after the settings are read.
     */
    public static void start(boolean freshInstall) {
        Settings.setProperty(KEY, startsAs(Settings.getProperty(KEY), freshInstall)); // written, so a second launch is not taken for an old install
    }

    public static String startsAs(@Nullable String stored, boolean freshInstall) {
        return stored != null ? stored : freshInstall ? SIMPLIFIED : ADVANCED;
    }

    /** "Simplified", "Advanced", and " + Beta" after either: the footer's words. */
    public static String label() {
        return (simplified() ? "Simplified" : "Advanced") + (beta() ? " + Beta" : "");
    }

    /** Run on every change of either switch, and when something is opened or closed in Simplified. */
    public static void addListener(Runnable r) {
        listeners.add(r);
    }

    /** The stored settings were replaced from outside (imported preferences): show what they say now. */
    public static void settingsReplaced() {
        brought.clear();
        changed();
    }

    private static void changed() {
        listeners.forEach(Runnable::run);
    }

    // ---- what the person, or something on their behalf, has opened ------------------------------

    /** Whether the panel or group {@code id} is open in Simplified, by whoever. */
    public static boolean isOpen(String id) {
        return brought.contains(id) || kept().contains(id);
    }

    /** The person's own choice: remembered until they change it. */
    public static void keep(String id, boolean open) {
        Set<String> ids = kept();
        brought.remove(id);
        if (open ? ids.add(id) : ids.remove(id))
            Settings.setProperty(KEPT, String.join("|", ids));
        changed();
    }

    /** Opened for the person (a tour, a search, a toolbar button): there until the next launch or switch. */
    public static void bring(String id) {
        if (!isOpen(id) && brought.add(id))
            changed();
    }

    private static Set<String> kept() {
        String stored = Settings.getProperty(KEPT);
        return stored == null || stored.isBlank() ? new LinkedHashSet<>() : new LinkedHashSet<>(Arrays.asList(stored.split("\\|")));
    }

    // ---- the person's own choice, command by command ---------------------------------------------

    /** The command a toolbar button runs or stands for: its own id unless the command has another name. */
    public static String commandOf(String tool) {
        return TOOL_COMMANDS.getOrDefault(tool, tool);
    }

    @Nullable
    private static Choice choice(String id) {
        String stored = ALWAYS.contains(id) ? null : Settings.getProperty(HIDE_PREFIX + id);
        return switch (stored == null ? "" : stored) {
            case "show" -> new Choice(false, null);
            case "hide" -> new Choice(true, null);
            case "hide on" -> new Choice(true, true);
            case "hide off" -> new Choice(true, false);
            default -> null; // nothing stored, or a value of a later version: the shipped list
        };
    }

    /** Whether Simplified tucks the command {@code id} away, in any of its places. */
    public static boolean tucks(String id) {
        Choice c = choice(id);
        return c == null ? listed(id) != null || listedTool(id) : c.hide;
    }

    /** Whether Simplified tucks the menu item away that has this command id or, for one that has none, this text. */
    public static boolean tucksItem(String item) {
        Choice c = choice(item);
        return c == null ? listed(item) != null : c.hide;
    }

    /** Whether Simplified tucks the toolbar button {@code tool} away. */
    public static boolean tucksTool(String tool) {
        Choice c = choice(commandOf(tool));
        return c == null ? DATA.tools.contains(tool) : c.hide;
    }

    /** The state in which the item or command {@code id} may be tucked away, or null when it has none: see {@link MenuEntry}. */
    @Nullable
    public static Object usual(String id) {
        Choice c = choice(id);
        if (c != null)
            return c.usual;
        MenuEntry e = listed(id);
        return e == null ? null : e.usual();
    }

    /** The same for a toolbar button: the shipped list is for a switch as the program starts it. */
    @Nullable
    public static Boolean usualTool(String tool) {
        Choice c = choice(commandOf(tool));
        return c == null ? Boolean.valueOf("corona".equals(tool)) : c.usual;
    }

    @Nullable
    private static MenuEntry listed(String item) {
        return DATA.menus.values().stream().flatMap(List::stream).filter(e -> e.item().equals(item)).findFirst().orElse(null);
    }

    private static boolean listedTool(String id) {
        return DATA.tools.stream().anyMatch(t -> commandOf(t).equals(id));
    }

    /** Whether the command may be hidden at all: never the ways back. */
    public static boolean mayHide(String id) {
        return !ALWAYS.contains(id) && ActionCatalog.get(id) != null;
    }

    /**
     * Hide or show the command {@code id} in Simplified: its menu item and its toolbar button. A switch
     * is hidden in the state it has now, and comes back when that changes. Returns why it was refused,
     * or null when it was applied and kept.
     */
    @Nullable
    public static String setTucked(String id, boolean hide) {
        if (ActionCatalog.get(id) == null)
            return "no command '" + id + "'";
        if (ALWAYS.contains(id))
            return "This one always stays: it is a way back to what is hidden.";
        Boolean state = ActionCatalog.state(id);
        Settings.setProperty(HIDE_PREFIX + id, asShipped(id, hide, state) ? "" : hide ? state == null ? "hide" : state ? "hide on" : "hide off" : "show");
        changed();
        return null;
    }

    private static boolean asShipped(String id, boolean hide, @Nullable Boolean state) {
        MenuEntry item = listed(id);
        if (!hide)
            return item == null && !listedTool(id);
        boolean button = listedTool(id);
        ActionCatalog.Entry e = ActionCatalog.get(id);
        if (item == null && (!button || e == null || !e.menuPath().isEmpty())) // not listed, or its button is and its menu item is not
            return false;
        Object usual = item != null && item.usual() != null ? item.usual() : button ? (Object) "toggleCorona".equals(id) : null;
        return state == null || !(usual instanceof Boolean b) || b.equals(state);
    }

    /** Whether the person chose for this command, rather than the program. */
    public static boolean isChosen(String id) {
        return choice(id) != null;
    }

    /** Back to the shipped list, for one command. */
    public static void resetTucked(String id) {
        if (!isChosen(id))
            return;
        Settings.setProperty(HIDE_PREFIX + id, "");
        changed();
    }

    /** Back to the shipped list, for all of them. */
    public static void resetAllTucked() {
        List<String> chosen = ActionCatalog.all().stream().map(ActionCatalog.Entry::id).filter(InterfaceMode::isChosen).toList();
        chosen.forEach(id -> Settings.setProperty(HIDE_PREFIX + id, ""));
        if (!chosen.isEmpty())
            changed();
    }

    // ---- the lists -----------------------------------------------------------------------------

    public static Map<String, List<MenuEntry>> menus() {
        return DATA.menus;
    }

    public static Set<String> tools() {
        return DATA.tools;
    }

    public static Set<String> panels() {
        return DATA.panels;
    }

    public static Map<String, Rows> rows() {
        return DATA.rows;
    }

    public static List<Beta> betaFeatures() {
        return DATA.beta;
    }

    /** Whether {@code id} names a beta feature's control while beta features are off: the search leaves it out. */
    public static boolean hiddenBeta(String id) {
        return !beta() && DATA.beta.stream().anyMatch(b -> b.id().equals(id));
    }

    /** The names of the beta features that are off, for the search to lead to the switch that shows them. */
    public static String hiddenBetaTitles() {
        return beta() ? "" : String.join(" ", DATA.beta.stream().map(b -> b.title() + " " + b.about()).toList());
    }

    /** What the search adds after a result's place: " > Advanced", ", hidden", ", beta" or nothing. */
    public static String tag(String id) {
        if (DATA.beta.stream().anyMatch(b -> b.id().equals(id)))
            return ", beta";
        if (silent() && tucks(id))
            return ", hidden";
        ActionCatalog.Entry e = ActionCatalog.get(id);
        return simplified() && tucksItem(id) && e != null && !e.menuPath().isEmpty() ? " > Advanced" : "";
    }

    private InterfaceMode() {}
}
