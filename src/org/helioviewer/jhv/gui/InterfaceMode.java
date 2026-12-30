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
 * <p>What is tucked away is data, resources/data/interface-mode.json. docs/interface-modes.md has the
 * reasons.
 */
public final class InterfaceMode {

    static final String KEY = "ui.interfaceMode";
    static final String BETA = "ui.betaFeatures";
    /** What the person opened themselves in Simplified, so it is there next time: '|' between ids. */
    static final String KEPT = "ui.simplifiedKeeps";
    private static final String SIMPLIFIED = "simplified";
    private static final String ADVANCED = "advanced";

    /** One menu item to move, and the state it has when nobody has changed it (null: it has none). */
    public record MenuEntry(String item, @Nullable Object usual) {}

    /** One beta feature: {@code id} is its control's component name, or its command's id when it is a menu item; {@code panel} where that lives. */
    public record Beta(String id, String title, String panel, String about) {}

    /** The settings of one "+ N more settings" group, as the documents and the search name them. */
    public record Rows(String panel, List<String> rows) {}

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

    /** What the search adds after a result's place: " > Advanced", ", beta" or nothing. */
    public static String tag(String id) {
        if (DATA.beta.stream().anyMatch(b -> b.id().equals(id)))
            return ", beta";
        if (simplified() && DATA.menus.values().stream().flatMap(List::stream).anyMatch(e -> e.item().equals(id)))
            return " > Advanced";
        return "";
    }

    private InterfaceMode() {}
}
