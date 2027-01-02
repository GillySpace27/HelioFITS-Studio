package org.helioviewer.jhv.gui.component;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.EventQueue;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import javax.annotation.Nullable;
import javax.swing.AbstractButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JSlider;
import javax.swing.JSpinner;

import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.display.Compare;
import org.helioviewer.jhv.display.Display;
import org.helioviewer.jhv.display.SurfaceModel;
import org.helioviewer.jhv.gui.ActionCatalog;
import org.helioviewer.jhv.gui.ComponentUtils;
import org.helioviewer.jhv.gui.InterfaceMode;
import org.helioviewer.jhv.gui.MainFrame;
import org.helioviewer.jhv.gui.registry.ControlRegistry;
import org.helioviewer.jhv.gui.registry.Dispatch;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.selector.LayerOptionSections;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Simplified, Advanced and Beta (gui/InterfaceMode.java, docs/interface-modes.md), on the real window.
 *
 * <p>The promise is that a control the Simplified interface tucks away is never more than three clicks
 * from the opening window, so the clicks are made, not computed: each path below opens what a person
 * would open, on the components the person would press, and the control has to be there for the last
 * click. "The last click" is the one on the control itself; for a list of choices, the one that opens it.
 *
 * <p>Also pinned: every name in interface-mode.json is something real; switching there and back leaves
 * the menus, the toolbar, the sidebars and the stored settings as they were; a control in use is never
 * hidden, whoever changed it; commands work the same in every mode; a new installation starts Simplified
 * and an existing one stays Advanced; the Beta menu stands before Help and only while beta is on.
 *
 * <p>Run (from the repository root; needs a display):
 * java -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.gui.component.InterfaceModeCheck
 */
public final class InterfaceModeCheck {

    private static final int LIMIT = 3;
    private static final String FIXTURE = "extra/test/data/mrzqs260301t2314c2308_169.fits"; // as ImageLayerFoldsCheck

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static List<Component> all(Container root) {
        List<Component> out = new ArrayList<>();
        for (Component c : root.getComponents()) {
            out.add(c);
            if (c instanceof Container k)
                out.addAll(all(k));
        }
        return out;
    }

    private static boolean isControl(Component c) {
        return (c instanceof AbstractButton && !(c instanceof CollapsiblePane)) || c instanceof JSlider || c instanceof JComboBox<?> || c instanceof JSpinner;
    }

    /** On screen as far as {@code top}, which the caller has just put on screen. */
    private static boolean shown(Component c, Component top) {
        for (Component p = c; p != null; p = p.getParent()) {
            if (!p.isVisible())
                return false;
            if (p == top)
                return true;
        }
        return false;
    }

    /** The controls of {@code root} that a person cannot press now, by what they say. */
    private static List<String> unreachable(Container root, Component top) {
        List<String> out = new ArrayList<>();
        for (Component c : root instanceof Component r && isControl(r) ? List.<Component>of(r) : all(root))
            if (isControl(c) && c.getParent() instanceof Container parent && !isControl(parent) && !shown(c, top) && !hiddenByOwner(c, root))
                out.add(c.getName() != null ? c.getName() : c instanceof AbstractButton b ? b.getText() : c.getClass().getSimpleName());
        return out;
    }

    // A row can also be hidden because it does not apply (Disk outside Helioradial, in any mode): not this feature's doing.
    private static boolean hiddenByOwner(Component c, Component top) {
        for (Component p = c; p != null; p = p.getParent()) {
            if (ComponentUtils.isHeld(p))
                return false;
            if (p instanceof CollapsiblePane pane && !pane.isExpanded())
                return false; // one more fold to open is one more click
            if (p == top)
                break;
        }
        return true;
    }

    private static List<String> dump(JMenuBar bar) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < bar.getMenuCount(); i++)
            if (bar.getMenu(i) instanceof JMenu m)
                dump(m, "", out);
        return out;
    }

    private static void dump(JMenu m, String indent, List<String> out) {
        out.add(indent + m.getText() + (m.isVisible() ? "" : " (hidden)"));
        for (Component c : m.getMenuComponents())
            if (c instanceof JMenu sub)
                dump(sub, indent + "  ", out);
            else
                out.add(indent + "  " + (c instanceof JMenuItem i ? i.getText() : "--"));
    }

    /** The first place two dumps part, for the message. */
    private static String differ(List<String> a, List<String> b) {
        for (int i = 0; i < Math.max(a.size(), b.size()); i++)
            if (i >= a.size() || i >= b.size() || !a.get(i).equals(b.get(i)))
                return a.subList(Math.max(0, i - 2), Math.min(a.size(), i + 3)) + " and " + b.subList(Math.max(0, i - 2), Math.min(b.size(), i + 3));
        return "";
    }

    private static JMenu menu(JMenuBar bar, String title) {
        for (int i = 0; i < bar.getMenuCount(); i++)
            if (bar.getMenu(i) instanceof JMenu m && title.equals(m.getText()))
                return m;
        return null;
    }

    private static Component item(JMenu menu, String name) {
        for (Component c : menu.getMenuComponents())
            if (name.equals(c.getName()) || c instanceof JMenuItem i && name.equals(i.getText()))
                return c;
        return null;
    }

    private static Map<String, String> stored() {
        Map<String, String> out = new TreeMap<>(Settings.own());
        out.keySet().removeAll(List.of("ui.interfaceMode", "ui.betaFeatures", "ui.simplifiedKeeps", "ui.simplifiedQuiet"));
        out.entrySet().removeIf(e -> (e.getKey().startsWith(InterfaceMode.HIDE_PREFIX) || e.getKey().startsWith("keys.")) && e.getValue().isEmpty()); // put back
        return out;
    }

    private static CollapsiblePane section(String title) {
        for (Component c : all(MainFrame.get().getContentPane()))
            if (c instanceof CollapsiblePane p && title.equals(p.getTitle()))
                return p;
        return null;
    }

    private static List<MorePanels.Footer> footers() {
        return all(MainFrame.get().getContentPane()).stream().filter(MorePanels.Footer.class::isInstance).map(MorePanels.Footer.class::cast).toList();
    }

    /** What the window does a few times a second. */
    private static void tick() {
        InterfaceMode.keep("nothing", !InterfaceMode.isOpen("nothing"));
    }

    private static int child(boolean mac) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(System.getProperty("java.home") + "/bin/java", "-Dhfs.modeChild=1", "-Dhfs.modeMac=" + mac,
                "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir")));
        if (Boolean.getBoolean("java.awt.headless"))
            cmd.add("-Djava.awt.headless=true");
        cmd.addAll(org.helioviewer.jhv.app.JvmExports.flags());
        cmd.addAll(List.of("-cp", System.getProperty("java.class.path"), InterfaceModeCheck.class.getName()));
        return new ProcessBuilder(cmd).inheritIO().start().waitFor();
    }

    public static void main(String[] args) throws Exception {
        // The Levels row needs java.desktop/sun.swing exported, as in ImageLayerFoldsCheck.
        if (System.getProperty("hfs.modeChild") == null) {
            int failed = child(false);
            if (failed == 0 && !System.getProperty("os.name").startsWith("Mac")) {
                System.out.println("The same with a Mac's menus:");
                failed = child(true);
            }
            System.exit(failed);
        }
        java.nio.file.Path home = Files.createTempDirectory("hfs-interface-mode");
        System.setProperty("user.home", home.toString()); // never the real settings
        File fits = new File(FIXTURE);
        if (!fits.isFile()) {
            expect("fixture " + FIXTURE + " readable from the repository root (run from there)", false);
            System.exit(1);
        }
        org.helioviewer.jhv.app.Platform.init();
        org.helioviewer.jhv.io.Directories.createPersistentDirs();
        org.helioviewer.jhv.io.Directories.createCacheDirs();
        org.helioviewer.jhv.io.DataSources.initSources(); // as HFStudio.main: before the settings
        Settings.load();
        org.helioviewer.jhv.app.AppInit.loadSpice();

        // Who starts in which mode
        expect("a folder with no settings is a new installation", Settings.isFresh());
        expect("an installation that has settings stays Advanced", "advanced".equals(InterfaceMode.startsAs(null, false)));
        expect("and a mode already stored is kept", "advanced".equals(InterfaceMode.startsAs("advanced", true)) && "simplified".equals(InterfaceMode.startsAs("simplified", false)));
        InterfaceMode.start(true);
        expect("a new installation starts Simplified, with beta off", InterfaceMode.simplified() && !InterfaceMode.beta());
        expect("the mode reads Simplified", "Simplified".equals(InterfaceMode.label()));

        // One block on the event thread and out: prepare() also starts the canvas, which nothing here needs.
        EventQueue.invokeAndWait(() -> {
            try {
                window(fits.getAbsoluteFile().toURI().toString());
            } catch (RuntimeException e) {
                e.printStackTrace();
                expect("no exception: " + e, false);
            }
            System.out.println(failures == 0 ? "InterfaceModeCheck: all ok" : "InterfaceModeCheck: " + failures + " FAILED");
            Runtime.getRuntime().halt(failures == 0 ? 0 : 1);
        });
    }

    /** The menus a Mac gets, on another system: Window is there, and Live Log is in it. Not a stand-in for a run on a Mac. */
    private static void macMenus() {
        try {
            java.lang.reflect.Field mac = org.helioviewer.jhv.app.Platform.class.getDeclaredField("isMacOS");
            mac.setAccessible(true);
            boolean was = mac.getBoolean(null);
            mac.setBoolean(null, true);
            List<Component> in = all(MainFrame.get().getContentPane());
            MainFrame.get().setJMenuBar(new MenuBar((ToolBar) in.stream().filter(ToolBar.class::isInstance).findFirst().orElseThrow(),
                    (org.helioviewer.jhv.gui.component.StatusPanel) in.stream().filter(org.helioviewer.jhv.gui.component.StatusPanel.class::isInstance).findFirst().orElseThrow()));
            mac.setBoolean(null, was); // the rest of the program is on the system it is on
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void window(String uri) {
        org.helioviewer.jhv.gui.UIGlobals.setLaf();
        MainFrame.prepare().pack();
        Palette.restoreOpen();
        if (Boolean.getBoolean("hfs.modeMac"))
            macMenus();
        JMenuBar bar = MainFrame.get().getJMenuBar();
        LayerOptionSections options = new LayerOptionSections(new JPanel(new BorderLayout()), new JPanel(new BorderLayout()), new JPanel(new BorderLayout()));
        ImageLayer layer = ImageLayer.createDetached(new JSONObject().put("uris", new JSONArray().put(uri)).put("imageParams", new JSONObject().put("pixelFootprint", true).put("pixelSampling", "BlockMean")).put("filter", "None"));
        options.setSelectedLayer(layer);

        // Advanced is what was there before: everything in place, nothing extra
        InterfaceMode.setSimplified(false);
        List<String> menusBefore = dump(bar);
        List<String> parkedBefore = ToolBar.parkedIds();
        Map<String, String> storedBefore = stored();
        expect("Advanced has no Advanced submenu", menusBefore.stream().noneMatch(s -> s.strip().equals("Advanced")));
        expect("Advanced has no more-settings row and no more-panels row", MoreSettings.groups().stream().filter(g -> g.id() != null).noneMatch(g -> g.row().isVisible())
                && footers().size() == 2 && footers().stream().noneMatch(Component::isVisible));
        expect("Advanced holds nothing back but beta", MoreSettings.groups().stream().filter(g -> g.id() != null).flatMap(g -> g.components().stream()).noneMatch(ComponentUtils::isHeld));
        InterfaceMode.setSimplified(true);

        JPanel fold = new JPanel();
        JPanel heldRow = new JPanel();
        JPanel inside = new JPanel();
        heldRow.add(inside);
        fold.add(heldRow);
        ComponentUtils.hold(heldRow, true);
        ComponentUtils.setVisible(fold, false);
        ComponentUtils.setVisible(fold, true);
        expect("a held row stays hidden when the section around it opens", !heldRow.isVisible());
        ComponentUtils.hold(heldRow, false);
        expect("and is not empty when it comes back", heldRow.isVisible() && inside.isVisible());

        menus(bar);
        tools();
        panels();
        rows();
        inUse(bar, layer);
        beta(bar, layer);
        chosen(bar);
        everything(bar);
        quiet(bar);

        Settings.setProperty("ui.betaFeatures", "true"); // as an imported preferences file writes it
        InterfaceMode.settingsReplaced();
        expect("imported preferences show at once", menu(bar, "Beta") instanceof JMenu m && m.isVisible());
        InterfaceMode.setBeta(false);

        InterfaceMode.setSimplified(false);
        List<String> after = dump(bar);
        expect("back in Advanced, every menu is in the order it had", after.equals(menusBefore));
        expect("and More holds what it held", ToolBar.parkedIds().equals(parkedBefore));
        Map<String, String> changed = new TreeMap<>(stored());
        changed.entrySet().removeAll(storedBefore.entrySet());
        changed.keySet().removeIf(k -> k.startsWith("ui.section.") || k.startsWith("display.") || k.startsWith("identify.")
                || k.startsWith("playback.") || k.startsWith("record.") || k.startsWith("video.")); // the headers clicked and the values set above
        expect("and no stored layout was rewritten " + changed.keySet(), changed.isEmpty());
        expect("Advanced is one click on the footer and one on its name", new org.helioviewer.jhv.gui.status.InterfaceModeChip().getName().equals("interfaceMode")
                && all(MainFrame.get().getContentPane()).stream().anyMatch(c -> "interfaceMode".equals(c.getName())));
        for (String id : List.of("simplifiedInterface", "betaFeatures"))
            expect(id + " is a command, in the menu its description names", ActionCatalog.get(id) != null
                    && item(menu(bar, ActionCatalog.get(id).menuPath().split("/")[0]), id) instanceof JCheckBoxMenuItem);
        toolInUse();
    }

    // ---- the person's own choice of what is hidden (Settings > Keybindings, Hide in Simplified) ----

    private static JMenu advanced(JMenuBar bar, String menu) {
        return item(menu(bar, menu), "Advanced") instanceof JMenu a ? a : new JMenu();
    }

    private static javax.swing.JTable table(org.helioviewer.jhv.gui.dialog.KeybindingsPanel panel) {
        return (javax.swing.JTable) all(panel).stream().filter(javax.swing.JTable.class::isInstance).findFirst().orElseThrow();
    }

    private static int row(javax.swing.JTable table, String title) {
        for (int r = 0; r < table.getRowCount(); r++)
            if (title.equals(table.getValueAt(r, 0)))
                return r;
        return -1;
    }

    private static String title(String id) {
        return ControlRegistry.get(id).title();
    }

    private static void chosen(JMenuBar bar) {
        List<String> before = dump(bar);
        List<String> parked = ToolBar.parkedIds();
        org.helioviewer.jhv.gui.dialog.KeybindingsPanel panel = new org.helioviewer.jhv.gui.dialog.KeybindingsPanel();
        javax.swing.JTable table = table(panel);
        int hide = table.getColumnCount() - 1;
        int save = row(table, title("saveSession"));
        expect("the Keybindings Manager has a Hide column", "Hide in Simplified".equals(table.getColumnName(hide)));
        expect("which shows what the program hides", Boolean.TRUE.equals(table.getValueAt(row(table, title("study")), hide)) && Boolean.FALSE.equals(table.getValueAt(save, hide)));

        table.setValueAt(true, save, hide);
        expect("a tick moves an everyday item to its menu's Advanced", item(menu(bar, "File"), "saveSession") == null && item(advanced(bar, "File"), "saveSession") != null
                && "hide".equals(Settings.getProperty("hide.saveSession")));
        table.setValueAt(false, save, hide);
        expect("unticked, it is back in its place and nothing is stored", dump(bar).equals(before) && Settings.getProperty("hide.saveSession").isEmpty());

        table.setValueAt(false, row(table, title("study")), hide);
        expect("a shipped one can be brought back too", item(menu(bar, "Managers"), "study") != null && "show".equals(Settings.getProperty("hide.study")));
        InterfaceMode.resetTucked("study");
        expect("and Reset hides it again", dump(bar).equals(before));

        InterfaceMode.setTucked("present", true);
        expect("one tick hides a command's menu item and its toolbar button", item(menu(bar, "View"), "present") == null && ToolBar.parkedIds().contains("present"));
        InterfaceMode.setTucked("toggleMultiview", true);
        expect("also where the button has a name of its own", ToolBar.parkedIds().contains("multiview"));
        org.helioviewer.jhv.app.state.ViewState.setMultiview(true);
        tick();
        expect("a switch the person hid comes back when it is no longer as they left it", !ToolBar.parkedIds().contains("multiview"));
        org.helioviewer.jhv.app.state.ViewState.setMultiview(false);
        tick();
        expect("and goes when it is", ToolBar.parkedIds().contains("multiview"));
        InterfaceMode.resetTucked("toggleMultiview");
        org.helioviewer.jhv.app.state.ViewState.setMultiview(true);
        InterfaceMode.setTucked("toggleMultiview", true);
        expect("one hidden while it is on stays hidden while it is on", ToolBar.parkedIds().contains("multiview"));
        org.helioviewer.jhv.app.state.ViewState.setMultiview(false);
        tick();
        expect("and comes back when it goes off", !ToolBar.parkedIds().contains("multiview"));
        boolean under = ActionCatalog.state("identifyUnderCursor");
        InterfaceMode.setTucked("identifyUnderCursor", true);
        expect("a ticked item hides as it stands", item(menu(bar, "View"), "identifyUnderCursor") == null);
        ActionCatalog.get("identifyUnderCursor").action().actionPerformed(new java.awt.event.ActionEvent(panel, 0, ""));
        tick();
        expect("and comes back when something changes it", ActionCatalog.state("identifyUnderCursor") != under && item(menu(bar, "View"), "identifyUnderCursor") != null);
        ActionCatalog.get("identifyUnderCursor").action().actionPerformed(new java.awt.event.ActionEvent(panel, 0, ""));

        for (String id : List.of("simplifiedInterface", "betaFeatures", "quietInterface", "hiddenControls", "keybindingsManager", "searchControls"))
            expect(id + " cannot be hidden: it is a way back", InterfaceMode.setTucked(id, true) != null && !InterfaceMode.tucks(id) && !table.isCellEditable(row(table, title(id)), hide));
        Settings.setProperty("hide.keybindingsManager", "hide"); // a settings file from somewhere else
        Settings.setProperty("hide.noSuchCommand", "hide");
        Settings.setProperty("hide.openSession", "a value of a later version");
        InterfaceMode.settingsReplaced();
        expect("not from a settings file either, and what it cannot read is left out", item(menu(bar, "Managers"), "keybindingsManager") != null && item(menu(bar, "File"), "openSession") != null);
        expect("a command that is not there is refused", InterfaceMode.setTucked("noSuchCommand", true) != null);
        expect("one with no item or button of its own has no box", !table.isCellEditable(row(table, title("foldLeftPanel1")), hide) && table.isCellEditable(save, hide));
        for (String id : List.of("hide.keybindingsManager", "hide.noSuchCommand", "hide.openSession"))
            Settings.setProperty(id, "");

        InterfaceMode.resetAllTucked();
        expect("Reset All puts menus and toolbar back as the program came", dump(bar).equals(before) && ToolBar.parkedIds().equals(parked));
        expect("Global Preferences carries the choices", org.helioviewer.jhv.app.GlobalPreferences.classify("hide.study", "show") == org.helioviewer.jhv.app.GlobalPreferences.Kind.SETTING);

        Dispatch.Result r = Dispatch.invoke("simplifiedSet", new JSONObject().put("hide", new JSONArray().put("saveSession")).put("show", new JSONArray().put("study")));
        List<Object> hidden = r.value() == null ? List.of() : r.value().getJSONArray("hidden").toList();
        expect("simplifiedSet does what the column does", r.ok() && hidden.contains("saveSession") && !hidden.contains("study") && item(menu(bar, "File"), "saveSession") == null);
        expect("and refuses what the column has no box for, changing nothing", !Dispatch.invoke("simplifiedSet", new JSONObject().put("reset", new JSONArray().put("study")).put("hide", new JSONArray().put("searchControls"))).ok()
                && InterfaceMode.isChosen("study"));
        InterfaceMode.resetAllTucked();
    }

    // Whatever the program hides, the person can bring back: each has its box, and a command, a value to set or a reason
    private static void everything(JMenuBar bar) {
        List<String> before = dump(bar);
        List<String> parked = ToolBar.parkedIds();
        Set<String> ids = new LinkedHashSet<>();
        InterfaceMode.menus().values().forEach(l -> l.forEach(e -> ids.add(e.item())));
        InterfaceMode.tools().forEach(t -> ids.add(InterfaceMode.commandOf(t)));
        InterfaceMode.panels().forEach(p -> ids.add(InterfaceMode.commandOfPanel(p)));
        InterfaceMode.rows().values().forEach(r -> ids.addAll(r.rows()));
        List<String> noBox = ids.stream().filter(id -> !MenuModes.canHide(id)).toList();
        expect("each of the " + ids.size() + " things the program hides has a box in the Hide column " + noBox, noBox.isEmpty());
        List<String> bare = ids.stream().filter(id -> ActionCatalog.get(id) == null && ControlRegistry.get(id).noKey() == null).toList();
        expect("and is a command, or says why it has no key " + bare, bare.isEmpty());

        InterfaceMode.setSimplified(false); // what the tests above used, and so left out, goes back first
        InterfaceMode.setSimplified(true);
        ids.forEach(id -> InterfaceMode.setTucked(id, false));
        expect("all brought back: no Advanced submenu", dump(bar).stream().noneMatch(s -> s.strip().equals("Advanced")));
        expect("no + row in a panel or a sidebar", MoreSettings.groups().stream().filter(g -> g.id() != null).noneMatch(g -> g.row().isVisible()) && footers().stream().noneMatch(Component::isVisible));
        List<String> held = MoreSettings.groups().stream().filter(g -> g.id() != null).flatMap(g -> g.components().stream()).filter(ComponentUtils::isHeld).map(Component::getName).toList();
        expect("no row held back but the beta ones, which are not offered " + held, held.isEmpty());
        List<String> closed = InterfaceMode.panels().stream().filter(t -> section(t) != null && !section(t).isVisible()).toList();
        expect("every section back in its sidebar " + closed, closed.isEmpty());
        expect("and nothing extra in More", ToolBar.awayIds().isEmpty());
        InterfaceMode.resetAllTucked();
        InterfaceMode.setSimplified(false); // so that what was brought out goes
        InterfaceMode.setSimplified(true);
        expect("Reset All hides them again", dump(bar).equals(before) && ToolBar.parkedIds().equals(parked) && footers().stream().allMatch(Component::isVisible));

        for (String[] one : new String[][]{{"toggleBundleData", "playback"}, {"projectionDisk", "projection"}, {"layerBlend", "layerOptions"}}) {
            long all = held(one[1]);
            InterfaceMode.setTucked(one[0], false);
            long less = held(one[1]);
            InterfaceMode.resetTucked(one[0]);
            expect(one[0] + ": unticked, its row alone comes back", less < all && held(one[1]) == all);
        }
        expect("one more section can be hidden than the program does", section("Track CME").isVisible() && InterfaceMode.setTucked("showTrackCme", true) == null && MorePanels.holds("showTrackCme") && !section("Track CME").isVisible());
        InterfaceMode.resetTucked("showTrackCme");
        expect("and comes back", section("Track CME").isVisible());

        java.util.Map<String, Boolean> was = new TreeMap<>();
        List<String> stuck = new ArrayList<>();
        for (String id : List.of("toggleAutoResetView", "toggleWhiteBackground", "toggleToolbar", "toggleToolbarText", "toggleStatusBar", "toggleClippedPixels", "togglePixelDensity",
                "toggleDither", "toggleAutoRefresh", "toggleKeyframes", "toggleTimelinesStrip", "toggleBundleData", "toggleLiveChanges", "toggleSurfaceFrom", "toggleEachObserver", "toggleObserverSky")) {
            Boolean first = ActionCatalog.state(id);
            boolean ok = Dispatch.invoke(id, new JSONObject()).ok() && !first.equals(ActionCatalog.state(id));
            Component item = MenuModes.item(id);
            ok &= item == null || ((JCheckBoxMenuItem) item).getState() == ActionCatalog.state(id);
            ok &= Dispatch.invoke(id, new JSONObject()).ok() && first.equals(ActionCatalog.state(id));
            if (!ok)
                stuck.add(id);
            was.put(id, first);
        }
        expect("every switch turns over and back, its menu tick with it (" + was.size() + ") " + stuck, stuck.isEmpty());
        expect("a switch with nothing to act on says so to a script", !Dispatch.invoke("toggleSpacecraft", new JSONObject()).ok()
                && !Dispatch.invoke("nextPixelSampling", new JSONObject()).ok() && !Dispatch.invoke("toggleOutsideView", new JSONObject()).ok());
        stuck.clear();
        for (String id : List.of("nextHdrBrightness", "nextHdrMapping", "nextHdrKnee", "nextClock", "nextSurface")) {
            List<org.helioviewer.jhv.gui.SettingCommands.Choice> choices = org.helioviewer.jhv.gui.SettingCommands.choices(id);
            Set<String> seen = new LinkedHashSet<>();
            String first = choice(choices);
            for (int i = 0; i < choices.size(); i++) {
                Dispatch.invoke(id, new JSONObject());
                seen.add(choice(choices));
            }
            if (seen.size() != choices.size() || !choice(choices).equals(first))
                stuck.add(id + seen);
        }
        expect("every list goes round all its choices and back to where it was " + stuck, stuck.isEmpty());
        JMenu knee = (JMenu) MenuModes.item("nextHdrKnee");
        Dispatch.invoke("nextHdrKnee", new JSONObject());
        expect("and its menu shows the one in force", java.util.Arrays.stream(knee.getMenuComponents()).filter(c -> ((JMenuItem) c).isSelected()).map(c -> ((JMenuItem) c).getText()).toList()
                .equals(List.of(choice(org.helioviewer.jhv.gui.SettingCommands.choices("nextHdrKnee")))));
        Dispatch.invoke("nextHdrKnee", new JSONObject());
        Dispatch.invoke("nextHdrKnee", new JSONObject());
        for (Object[] tool : new Object[][]{{"toolPan", "PAN"}, {"toolAxis", "AXIS"}, {"toolRotate", "ROTATE"}}) {
            Dispatch.invoke((String) tool[0], new JSONObject());
            expect(tool[0] + " chooses the tool", tool[1].equals(org.helioviewer.jhv.input.InputController.getMode().name()));
        }
    }

    private static String choice(List<org.helioviewer.jhv.gui.SettingCommands.Choice> choices) {
        return choices.stream().filter(c -> c.on().getAsBoolean()).map(org.helioviewer.jhv.gui.SettingCommands.Choice::label).findFirst().orElse("none");
    }

    // The quiet setting: no row, menu or button leads to what is hidden, and everything still has a way back
    private static void quiet(JMenuBar bar) {
        List<String> before = dump(bar);
        List<String> parked = ToolBar.parkedIds();
        Set<String> away = ToolBar.awayIds();
        expect("toolbar buttons are hidden to begin with", !away.isEmpty() && parked.containsAll(away.stream().filter(id -> ToolBar.shownIds().contains(id)).toList()));
        InterfaceMode.setQuiet(true);
        List<String> now = dump(bar);
        expect("quiet: no Advanced submenu", now.stream().noneMatch(s -> s.strip().equals("Advanced")));
        List<String> untidy = new ArrayList<>();
        for (int i = 0; i < bar.getMenuCount(); i++) {
            Component[] items = bar.getMenu(i) == null ? new Component[0] : bar.getMenu(i).getMenuComponents();
            for (int k = 0; k < items.length; k++)
                if (items[k] instanceof javax.swing.JSeparator && (k == 0 || k == items.length - 1 || items[k - 1] instanceof javax.swing.JSeparator))
                    untidy.add(bar.getMenu(i).getText());
        }
        expect("quiet: no rule left at an end or beside another " + untidy, untidy.isEmpty());
        expect("quiet: no + row in a panel or a sidebar", MoreSettings.groups().stream().filter(g -> g.id() != null).noneMatch(g -> g.row().isVisible()) && footers().stream().noneMatch(Component::isVisible));
        expect("quiet: none of them in More", ToolBar.parkedIds().stream().noneMatch(away::contains) && !away.isEmpty());
        JMenu tools = menu(bar, "Tools");
        tools.setSelected(true); // opens it as far as its listener is concerned
        for (javax.swing.event.MenuListener l : tools.getMenuListeners())
            l.menuSelected(new javax.swing.event.MenuEvent(tools));
        expect("quiet: nor in Tools, which still has the others", item(tools, "Grid") == null && item(tools, "Projection") != null);
        tools.setSelected(false);
        tools.removeAll(); // as it was before anybody opened it

        // Shortcuts: no menu holds these now, so CommandKeys has to
        int tried = 0;
        List<String> dead = new ArrayList<>();
        for (ActionCatalog.Entry e : ActionCatalog.all()) {
            javax.swing.KeyStroke ks = org.helioviewer.jhv.gui.registry.KeyBindings.current(e.id());
            if (ks == null || !InterfaceMode.tucksItem(e.id()))
                continue;
            tried++;
            if (CommandKeys.commandFor(press(bar, ks)) != e.action())
                dead.add(e.id());
        }
        expect("quiet: the shortcuts of all " + tried + " hidden commands that have one still run them " + dead, tried > 0 && dead.isEmpty());
        InterfaceMode.setTucked("paste", true);
        InterfaceMode.setTucked("copyFrame", true);
        javax.swing.KeyStroke paste = org.helioviewer.jhv.gui.registry.KeyBindings.current("paste");
        expect("quiet: but a key the text field with the keyboard uses itself stays its own", paste != null
                && CommandKeys.commandFor(press(bar, paste)) == ActionCatalog.get("paste").action() && CommandKeys.commandFor(press(new javax.swing.JTextField(), paste)) == null);

        for (String id : List.of("undo", "redo", "clearAnnotations"))
            InterfaceMode.setTucked(id, true);
        expect("quiet: a menu with nothing left in it goes", !menu(bar, "Edit").isVisible());
        InterfaceMode.resetAllTucked();
        expect("and comes back with its items " + differ(now, dump(bar)), menu(bar, "Edit").isVisible() && dump(bar).equals(now));

        // Commands with no menu item, and the person's own values: the same
        javax.swing.KeyStroke mine = javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_F7, 0);
        expect("a key is free to bind to a command no menu has", org.helioviewer.jhv.gui.registry.KeyBindings.set("nextSurface", mine) == null);
        SurfaceModel surface = Display.getSurfaceModel();
        expect("the key press runs it, function keys alone included", CommandKeys.onKey(press(bar, mine)) && Display.getSurfaceModel() != surface);
        CommandKeys.onKey(new java.awt.event.KeyEvent(bar, java.awt.event.KeyEvent.KEY_RELEASED, 0, 0, java.awt.event.KeyEvent.VK_F7, java.awt.event.KeyEvent.CHAR_UNDEFINED));
        Display.setSurfaceModel(surface);
        org.helioviewer.jhv.gui.registry.KeyBindings.reset("nextSurface");
        org.helioviewer.jhv.gui.registry.SetValues.Entry disk = org.helioviewer.jhv.gui.registry.SetValues.add(org.helioviewer.jhv.gui.registry.SetValues.setting("disk"), "0.75");
        double scale = Display.getDiskScale();
        expect("a Set to row takes a key", org.helioviewer.jhv.gui.registry.KeyBindings.set(disk.id(), mine) == null);
        expect("which puts the setting at its value", CommandKeys.onKey(press(bar, mine)) && Display.getDiskScale() == 0.75 && scale != 0.75);
        CommandKeys.onKey(new java.awt.event.KeyEvent(bar, java.awt.event.KeyEvent.KEY_RELEASED, 0, 0, java.awt.event.KeyEvent.VK_F7, java.awt.event.KeyEvent.CHAR_UNDEFINED));
        JSlider slider = (JSlider) all(MainFrame.get().getContentPane()).stream().filter(c -> "projectionDisk".equals(c.getName())).findFirst().orElseThrow();
        ((ToolBar) all(MainFrame.get().getContentPane()).stream().filter(ToolBar.class::isInstance).findFirst().orElseThrow()).paletteTick();
        expect("and its slider follows, without writing back what it rounds to", slider.getValue() == ProjectionPaletteContent.diskScaleToSlider(0.75) && Display.getDiskScale() == 0.75);
        Display.setDiskScale(scale);
        javax.swing.JTable keys = table(new org.helioviewer.jhv.gui.dialog.KeybindingsPanel());
        int own = row(keys, disk.title());
        expect("the table lists it with its key and no Hide box " + disk.title(), own >= 0 && keys.getValueAt(own, 2).toString().contains("F7") && !keys.isCellEditable(own, 3));
        org.helioviewer.jhv.gui.registry.SetValues.remove(disk.id());
        Map<String, String> none = Map.of("rotate90", "N/A", "layerFourier", "N/A", "toggleHdrCanvas", "N/A", "projectionDisk", "Set a value...", "layerFits", "Set a value...");
        List<String> wrong = new ArrayList<>();
        none.forEach((id, says) -> {
            int r = row(keys, title(id));
            Component cell = r < 0 ? null : keys.prepareRenderer(keys.getCellRenderer(r, 2), r, 2);
            if (r < 0 || !says.equals(keys.getValueAt(r, 2)) || cell.isEnabled() || !keys.isCellEditable(r, 3) || org.helioviewer.jhv.gui.registry.KeyBindings.noKey(id) == null
                    || org.helioviewer.jhv.gui.registry.KeyBindings.set(id, mine) == null)
                wrong.add(id);
        });
        expect("a control no key suits is greyed, says N/A or offers a value, and still has its Hide box " + wrong, wrong.isEmpty());

        // The ways back
        List<String> footer = java.util.Arrays.stream(org.helioviewer.jhv.gui.status.InterfaceModeChip.menu().getComponents())
                .filter(JMenuItem.class::isInstance).map(c -> ((JMenuItem) c).getText()).toList();
        expect("the footer lists Hidden controls and the quiet switch " + footer, footer.contains("Hidden controls...") && footer.stream().anyMatch(s -> s.startsWith("Quiet")));
        org.helioviewer.jhv.gui.dialog.SettingsDialog settings = new org.helioviewer.jhv.gui.dialog.SettingsDialog();
        settings.selectTab("Keybindings");
        javax.swing.JTabbedPane tabs = (javax.swing.JTabbedPane) all(settings.getContentPane()).stream().filter(javax.swing.JTabbedPane.class::isInstance).findFirst().orElse(null);
        expect("Settings opens on the Keybindings tab the first time too", tabs != null && "Keybindings".equals(tabs.getTitleAt(tabs.getSelectedIndex())));
        org.helioviewer.jhv.gui.dialog.KeybindingsPanel panel = new org.helioviewer.jhv.gui.dialog.KeybindingsPanel();
        javax.swing.JTable table = table(panel);
        AbstractButton only = (AbstractButton) all(panel).stream().filter(c -> c instanceof AbstractButton b && "Only hidden".equals(b.getText())).findFirst().orElseThrow();
        only.doClick(0);
        List<String> lost = new ArrayList<>();
        int listed = 0;
        for (ControlRegistry.Entry e : ControlRegistry.all())
            if (InterfaceMode.tucks(e.id()) && MenuModes.canHide(e.id())) {
                listed++;
                int r = row(table, title(e.id()));
                if (r < 0 || !table.isCellEditable(r, table.getColumnCount() - 1))
                    lost.add(e.id());
            }
        expect("Only hidden lists every hidden command, with its box, and nothing else (" + listed + ") " + lost, lost.isEmpty() && table.getRowCount() == listed);
        table.setValueAt(false, row(table, title("activityWindow")), table.getColumnCount() - 1);
        expect("unticked there, it is back in its menu", item(menu(bar, "Managers"), "activityWindow") != null);
        InterfaceMode.resetAllTucked();
        expect("a tour or a search that points at a hidden button brings it to the bar", MoreSettings.bringOut(MainFrame.get(), "grid") && !ToolBar.awayIds().contains("grid"));

        boolean dither = Display.isDitherEnabled();
        Dispatch.Result r = Dispatch.invoke("displaySet", new JSONObject().put("dither", !dither));
        expect("the API sets a View switch wherever it is hidden " + (r.ok() ? "" : r.message()), r.ok() && Display.isDitherEnabled() != dither);
        tick();
        expect("which then shows, as anything in use does", item(menu(bar, "View"), "Dither Colour Banding") != null);
        Dispatch.invoke("displaySet", new JSONObject().put("dither", dither));

        InterfaceMode.setQuiet(false);
        InterfaceMode.setSimplified(false); // so that what was brought out goes
        InterfaceMode.setSimplified(true);
        expect("quiet off: the menus, More and the rows are as they were " + differ(before, dump(bar)), dump(bar).equals(before) && ToolBar.parkedIds().equals(parked) && footers().stream().allMatch(Component::isVisible));
        expect("and the API reaches a View switch in Advanced too", Dispatch.invoke("displaySet", new JSONObject().put("dither", dither)).ok());
    }

    private static java.awt.event.KeyEvent press(Component on, javax.swing.KeyStroke ks) {
        return new java.awt.event.KeyEvent(on, java.awt.event.KeyEvent.KEY_PRESSED, 0, ks.getModifiers(), ks.getKeyCode(), java.awt.event.KeyEvent.CHAR_UNDEFINED);
    }

    // Somebody who has Track on the bar: gone while it is off, back while it is on. Last, because it writes an order.
    private static void toolInUse() {
        List<String> order = new ArrayList<>(ToolbarOrder.barIds(ToolbarOrder.order(ToolBar.allTools().stream().map(ToolBar.Tool::id).collect(java.util.stream.Collectors.toSet()))));
        order.add("track");
        ToolbarOrder.setOrder(order);
        expect("Track on the bar in Advanced", !ToolBar.parkedIds().contains("track"));
        InterfaceMode.setSimplified(true);
        expect("Track off: in More in Simplified", ToolBar.parkedIds().contains("track"));
        ActionCatalog.get("toggleTracking").action().actionPerformed(new java.awt.event.ActionEvent(order, 0, "")); // what a key, the menu and the API all run
        tick();
        expect("its command works all the same, and brings the button back to the bar",
                org.helioviewer.jhv.app.state.ViewState.isTracking() && !ToolBar.parkedIds().contains("track"));
    }

    // Menu, Advanced, item
    private static void menus(JMenuBar bar) {
        for (Map.Entry<String, List<InterfaceMode.MenuEntry>> e : InterfaceMode.menus().entrySet()) {
            JMenu menu = menu(bar, e.getKey());
            if (menu == null) {
                expect("there is a menu " + e.getKey(), false);
                continue;
            }
            List<String> bad = new ArrayList<>();
            JMenu advanced = item(menu, "Advanced") instanceof JMenu a ? a : null;
            for (InterfaceMode.MenuEntry entry : e.getValue()) {
                int clicks = 1; // the menu
                JMenu window = entry.item().equals("liveLog") ? menu(bar, "Window") : null; // a Mac has it there
                JMenu inside = window == null ? advanced : item(window, "Advanced") instanceof JMenu a ? a : null;
                Component c = item(window == null ? menu : window, entry.item());
                if (c == null && inside != null) {
                    clicks++;
                    c = item(inside, entry.item());
                }
                clicks++; // the item, or for a list of choices the one that opens it
                if (c == null || clicks > LIMIT || clicks != LIMIT)
                    bad.add(entry.item() + (c == null ? " (not in the menu)" : " (" + clicks + " clicks)"));
            }
            expect(e.getKey() + ": " + e.getValue().size() + " items in Advanced, " + LIMIT + " clicks each " + bad, bad.isEmpty());
            Component[] items = menu.getMenuComponents();
            boolean tidy = items.length > 1 && items[items.length - 1] == advanced;
            for (int i = 1; i < items.length; i++)
                tidy &= !(items[i] instanceof javax.swing.JSeparator && items[i - 1] instanceof javax.swing.JSeparator);
            expect(e.getKey() + ": Advanced comes last, and no two rules touch", tidy && !(items[0] instanceof javax.swing.JSeparator));
        }
        if (menu(bar, "Window") instanceof JMenu window)
            windowList(window);
    }

    // A Mac's Window menu lists the open windows anew each time it opens, also while something in it is tucked away
    private static void windowList(JMenu window) {
        List<String> fixed = texts(window);
        expect("Window: Live Log is in Advanced, which comes last " + fixed, fixed.getLast().equals("Advanced") && !fixed.contains("Live Log..."));
        List<org.helioviewer.jhv.app.Session.WindowInfo> two = List.of(new org.helioviewer.jhv.app.Session.WindowInfo(1, "One", true), new org.helioviewer.jhv.app.Session.WindowInfo(2, "Two", false));
        for (int i = 0; i < 2; i++) // opened twice
            MenuModes.relist(window, () -> MenuBar.rebuildWindowList(window, two));
        List<String> listed = texts(window);
        expect("Window: opened twice, each window is listed once and Advanced still comes last " + listed,
                listed.stream().filter(List.of("One", "Two")::contains).toList().equals(List.of("One", "Two")) && listed.getLast().equals("Advanced") && !listed.contains("Live Log...") && !twoRules(listed));
        InterfaceMode.setSimplified(false);
        List<String> plain = texts(window);
        expect("Window: in the Advanced interface Live Log is back above the list " + plain,
                plain.subList(plain.size() - 5, plain.size()).equals(List.of("-", "Live Log...", "-", "One", "Two")) && !twoRules(plain));
        MenuModes.relist(window, () -> MenuBar.rebuildWindowList(window, List.of()));
        expect("Window: with none to list it ends in Live Log " + texts(window), texts(window).getLast().equals("Live Log..."));
        InterfaceMode.setSimplified(true);
        expect("Window: Simplified again, as it was", texts(window).equals(fixed));
    }

    private static List<String> texts(JMenu menu) {
        return java.util.Arrays.stream(menu.getMenuComponents()).map(c -> c instanceof JMenuItem i ? i.getText() : "-").toList();
    }

    private static boolean twoRules(List<String> texts) {
        return java.util.stream.IntStream.range(1, texts.size()).anyMatch(i -> texts.get(i).equals("-") && texts.get(i - 1).equals("-"));
    }

    // More, tool
    private static void tools() {
        Set<String> built = new LinkedHashSet<>(ToolBar.allTools().stream().map(ToolBar.Tool::id).toList());
        List<String> unknown = InterfaceMode.tools().stream().filter(id -> !built.contains(id)).toList();
        expect("every tool named is on this toolbar " + unknown, unknown.isEmpty());
        List<String> parked = ToolBar.parkedIds();
        List<String> gone = InterfaceMode.tools().stream().filter(id -> !parked.contains(id)
                && ToolBar.hiddenTools().stream().noneMatch(t -> t.id().equals(id))).toList(); // off the bar in Advanced too: the Tools menu has it
        expect("each of them is in More, 2 clicks, or off the bar by the person's own choice " + gone, gone.isEmpty());
        expect("the order for Simplified keeps everything it is given",
                new LinkedHashSet<>(ToolbarOrder.simplified(List.of("a", ToolbarOrder.SEPARATOR, "b", ToolbarOrder.SEPARATOR, "c", ToolbarOrder.MORE_DIVIDER, "d"), Set.of("b")))
                        .equals(new LinkedHashSet<>(List.of("a", ToolbarOrder.SEPARATOR, "c", ToolbarOrder.MORE_DIVIDER, "b", "d"))));
    }

    // + N more panels, its name, control
    private static void panels() {
        Set<String> seen = new LinkedHashSet<>();
        for (MorePanels.Footer footer : footers()) {
            expect("the more-panels row is on screen", footer.isVisible());
            for (Component c : footer.menu().getComponents()) {
                String title = ((JCheckBoxMenuItem) c).getText();
                CollapsiblePane pane = section(title);
                expect(title + " is tucked away", pane != null && !pane.isVisible());
                if (pane == null)
                    continue;
                seen.add(title);
                item(footer.menu(), title).doClick(0);
                List<String> far = unreachable(pane, pane);
                expect(title + ": two clicks show it open, and every control in it is the third " + far, pane.isVisible() && pane.isExpanded() && far.isEmpty());
                expect(title + ": it is remembered", Settings.getProperty("ui.simplifiedKeeps").contains("panel:" + title));
                item(footer.menu(), title).doClick(0);
                expect(title + ": unticked, it goes again", !pane.isVisible());
            }
        }
        for (String title : InterfaceMode.panels()) {
            if (seen.contains(title))
                continue;
            // Not in a sidebar until opened: More, its button, control
            ToolBar.Tool tool = ToolBar.allTools().stream().filter(t -> t.label().equals(title)).findFirst().orElse(null);
            expect(title + ": in no sidebar yet, so its button in More opens it", tool != null && ToolBar.parkedIds().contains(tool.id()));
        }
        CollapsiblePane grid = section("Grid");
        Palette.open("Grid"); // what its toolbar button, a layer's settings button and a tour do
        expect("a panel that is asked for by name comes out", grid != null && grid.isVisible());
        Settings.setProperty("ui.simplifiedKeeps", "");
        InterfaceMode.setSimplified(false);
        InterfaceMode.setSimplified(true);
        expect("and is tucked away again by the next switch", grid != null && !grid.isVisible());
    }

    private static JMenuItem item(JPopupMenu menu, String title) {
        for (Component c : menu.getComponents())
            if (c instanceof JMenuItem i && title.equals(i.getText()))
                return i;
        throw new IllegalStateException("no " + title);
    }

    // The section's header if it is folded, + N more settings, control
    private static void rows() {
        Set<String> built = new LinkedHashSet<>();
        for (MoreSettings group : MoreSettings.groups()) {
            if (group.id() == null)
                continue;
            built.add(group.id());
            expect(group.id() + ": its settings are held back " + group.components().stream().filter(c -> !ComponentUtils.isHeld(c)).map(c -> c.getClass().getSimpleName() + all(c).stream().filter(k -> k instanceof javax.swing.AbstractButton || k instanceof javax.swing.JLabel).map(k -> k instanceof AbstractButton b ? b.getText() : ((javax.swing.JLabel) k).getText()).toList()).toList(), group.components().stream().allMatch(ComponentUtils::isHeld));
            expect(group.id() + ": the row counts them (" + group.row().getText() + ")", group.row().getText().startsWith("+ "));
            Component top = topSection(group.row());
            int clicks = 1; // the section's header: worst case, folded
            if (top instanceof CollapsiblePane pane) {
                pane.setExpanded(false);
                pane.actionPerformed(new java.awt.event.ActionEvent(pane, java.awt.event.ActionEvent.ACTION_PERFORMED, "click"));
            }
            group.row().doClick(0);
            clicks++;
            List<String> far = new ArrayList<>();
            for (JComponent c : group.components())
                far.addAll(unreachable(c, top));
            clicks++;
            expect(group.id() + ": every control is there for click " + clicks + " " + far, clicks <= LIMIT && far.isEmpty());
            expect(group.id() + ": the row now closes them", group.row().getText().equals("Fewer settings"));
            group.row().doClick(0);
            expect(group.id() + ": and does", group.components().stream().allMatch(ComponentUtils::isHeld));
        }
        expect("every group in the list is built, and no other: " + built, built.equals(InterfaceMode.rows().keySet()));
    }

    private static Component topSection(Component c) {
        Component top = c;
        for (Component p = c; p != null; p = p.getParent()) {
            if (p.getParent() == null || p instanceof java.awt.Window)
                break;
            top = p;
            if (p instanceof CollapsiblePane pane && InterfaceMode.rows().values().stream().anyMatch(r -> r.panel().equals(pane.getTitle())))
                return pane;
        }
        return top;
    }

    private static MoreSettings group(String id) {
        return MoreSettings.groups().stream().filter(g -> id.equals(g.id())).findFirst().orElseThrow();
    }

    private static long held(String id) {
        return group(id).components().stream().filter(ComponentUtils::isHeld).count();
    }

    // Whatever is in use stays on screen, whoever changed it
    private static void inUse(JMenuBar bar, ImageLayer layer) {
        long before = held("projection");
        Display.setSurfaceModel(SurfaceModel.ThomsonSphere);
        MoreSettings.watch();
        expect("a surface set by a script brings out the Surface row and nothing else", held("projection") == before - 1);
        Display.setSurfaceModel(SurfaceModel.PlaneOfSky);
        MoreSettings.watch();
        expect("which does not vanish when the value goes back", held("projection") == before - 1);
        InterfaceMode.setSimplified(false);
        InterfaceMode.setSimplified(true);
        expect("until the next switch", held("projection") == before);

        before = held("layerOptions");
        layer.getDisplaySettings().setBlend(0.5);
        MoreSettings.watch();
        expect("a layer's changed Blend brings out its row", held("layerOptions") == before - 3); // label, slider, value
        layer.getDisplaySettings().setBlend(1);

        JMenu view = menu(bar, "View");
        Component density = item((JMenu) item(view, "Advanced"), "Show Pixel Density");
        ((JCheckBoxMenuItem) density).doClick(0);
        tick();
        expect("a ticked item leaves Advanced for its own place", item(view, "Show Pixel Density") == density && item((JMenu) item(view, "Advanced"), "Show Pixel Density") == null);
        ((JCheckBoxMenuItem) density).doClick(0);
        tick();
        expect("and goes back when it is unticked", item(view, "Show Pixel Density") == null);

        expect("Compare off is tucked away", !MorePanels.shows("Compare"));
        Compare.setMode(Compare.Mode.values()[1]);
        expect("Compare on is not", MorePanels.shows("Compare"));
        Compare.setMode(Compare.Mode.Off);
    }

    private static boolean saysBeta(JComponent c) {
        List<Component> near = new ArrayList<>(all(c));
        near.add(c);
        if (!(c instanceof AbstractButton) && c.getParent() != null)
            near.addAll(List.of(c.getParent().getComponents())); // a row's label stands beside its control
        return near.stream().anyMatch(k -> k instanceof AbstractButton b && String.valueOf(b.getText()).contains("(beta)")
                || k instanceof javax.swing.JLabel l && String.valueOf(l.getText()).contains("(beta)"));
    }

    private static List<String> buttonTexts(Container root) {
        return all(root).stream().filter(AbstractButton.class::isInstance).map(c -> String.valueOf(((AbstractButton) c).getText())).toList();
    }

    @Nullable
    private static JMenuItem menuItem(JMenuBar bar, String id) {
        for (int i = 0; i < bar.getMenuCount(); i++)
            if (bar.getMenu(i) instanceof JMenu m) {
                Component c = item(m, id);
                if (c == null && item(m, "Advanced") instanceof JMenu a)
                    c = item(a, id);
                if (c instanceof JMenuItem found)
                    return found;
            }
        return null;
    }

    private static boolean tidyRules(JMenuBar bar) {
        for (String title : List.of("Layers", "Movie")) {
            JMenu m = menu(bar, title);
            boolean rule = true; // the top edge counts as one
            for (Component c : m == null ? new Component[0] : m.getMenuComponents())
                if (c.isVisible()) {
                    if (rule && c instanceof javax.swing.JSeparator)
                        return false;
                    rule = c instanceof javax.swing.JSeparator;
                }
            if (rule)
                return false;
        }
        return true;
    }

    // The TIFF series is one choice of the Format list, and the rest of that list is not beta
    private static void tiff() {
        JComboBox<?> format = all(MainFrame.get().getContentPane()).stream().filter(c -> c instanceof JComboBox<?> && "recordTiff".equals(c.getName())).map(c -> (JComboBox<?>) c).findFirst().orElseThrow();
        String before = Settings.getProperty("video.format");
        List<String> rest = formats(format);
        expect("Format with beta off: every format but TIFF " + rest, !rest.contains("TIFF") && rest.size() == org.helioviewer.jhv.movie.ExportFormat.values().length - 1);
        InterfaceMode.setBeta(true);
        List<String> with = new ArrayList<>(rest);
        with.add("TIFF");
        expect("Format with beta on: TIFF too, last, and the choice in the box is as it was", formats(format).equals(with) && String.valueOf(before).equals(String.valueOf(Settings.getProperty("video.format"))));
        @SuppressWarnings("unchecked")
        javax.swing.ListCellRenderer<Object> renderer = (javax.swing.ListCellRenderer<Object>) format.getRenderer();
        List<String> read = new ArrayList<>();
        for (int i = 0; i < format.getItemCount(); i++)
            read.add(((javax.swing.JLabel) renderer.getListCellRendererComponent(new javax.swing.JList<>(), format.getItemAt(i), i, false, false)).getText());
        expect("only TIFF says (beta) " + read.getLast(), read.stream().filter(t -> t.contains("(beta)")).toList().equals(List.of(read.getLast())));
        InterfaceMode.setBeta(false);
        expect("beta off again: TIFF is gone", formats(format).equals(rest));
        Dispatch.Result r = Dispatch.invoke("recordingSet", new JSONObject().put("format", "tiff"));
        expect("a script can choose TIFF with beta off, and the list shows it " + (r.ok() ? "" : r.message()), format.getSelectedItem() == org.helioviewer.jhv.movie.ExportFormat.TIFF && "TIFF".equals(Settings.getProperty("video.format")));
        InterfaceMode.setBeta(true);
        InterfaceMode.setBeta(false);
        expect("while it is chosen it stays, with beta off", formats(format).equals(with) && format.getSelectedItem() == org.helioviewer.jhv.movie.ExportFormat.TIFF);
        Dispatch.invoke("recordingSet", new JSONObject().put("format", "png"));
        InterfaceMode.setBeta(true);
        InterfaceMode.setBeta(false);
        expect("with another format chosen it goes at the next change of mode, and that format stays chosen", formats(format).equals(rest) && format.getSelectedItem() == org.helioviewer.jhv.movie.ExportFormat.PNG);
        Dispatch.invoke("recordingSet", new JSONObject().put("format", before == null ? "h264" : before.toLowerCase(java.util.Locale.ROOT)));
    }

    private static List<String> formats(JComboBox<?> box) {
        return java.util.stream.IntStream.range(0, box.getItemCount()).mapToObj(i -> ((Enum<?>) box.getItemAt(i)).name()).toList();
    }

    private static void beta(JMenuBar bar, ImageLayer layer) {
        JMenu beta = menu(bar, "Beta");
        int at = beta == null ? -1 : bar.getComponentIndex(beta);
        expect("the Beta menu stands right before Help", at >= 0 && bar.getComponent(at + 1) == menu(bar, "Help"));
        expect("and is not there until beta is on", beta != null && !beta.isVisible());
        org.helioviewer.jhv.event.info.CactusTrackPanel.palette(); // makes its panel
        JPanel movie = SequencePaletteContent.wholeMovie(new org.helioviewer.jhv.layers.filters.SequencePanel(layer), layer); // the palette builds one per layer
        InterfaceMode.setSimplified(false); // Advanced shows everything there is to show, so what is missing is beta's doing
        for (InterfaceMode.Beta b : InterfaceMode.betaFeatures()) {
            ControlRegistry.Entry entry = ControlRegistry.get(b.id());
            expect(b.title() + ": the search and the Beta menu know the way to it", entry != null && (entry.kind() == ControlRegistry.Kind.COMMAND || entry.reveal() != null));
            boolean command = entry != null && entry.kind() == ControlRegistry.Kind.COMMAND;
            JComponent control = command ? menuItem(bar, b.id()) : MoreSettings.named(b.id());
            expect(b.title() + ": its control exists", control != null);
            if (control == null)
                continue;
            expect(b.title() + ": hidden with beta off in Advanced too, and left out of the search", !control.isVisible() && InterfaceMode.hiddenBeta(b.id()));
            expect(b.title() + ": searching for it leads to the switch", InterfaceMode.hiddenBetaTitles().contains(b.title()));
            InterfaceMode.setBeta(true);
            expect(b.title() + ": shown with beta on, and says (beta)", control.isVisible() && !InterfaceMode.hiddenBeta(b.id()) && saysBeta(control));
            expect(b.title() + ": listed in the Beta menu", beta != null && beta.isVisible() && (item(beta, b.title() + "...") != null || command && item(beta, b.title()) != null));
            InterfaceMode.setBeta(false);
            expect(b.title() + ": hidden again", !control.isVisible());
            expect(b.title() + ": and no rule left behind", tidyRules(bar));
        }
        JComponent restore = menuItem(bar, "restoreSkippedFrames");
        ImageLayer skipping = ImageLayer.createDetached(new JSONObject().put("skippedFrames", new JSONArray().put(1L)));
        org.helioviewer.jhv.layers.Layers.add(skipping);
        tick();
        expect("with a frame skipped, Restore Skipped Frames shows with beta off, and Skip does not",
                restore != null && restore.isVisible() && menuItem(bar, "skipFrame") instanceof JMenuItem skip && !skip.isVisible() && tidyRules(bar));
        org.helioviewer.jhv.layers.Layers.remove(skipping);
        tick();
        layer.getProcessingSettings().setSampling(org.helioviewer.jhv.image.ImageProcessingSettings.Sampling.Nearest);
        MoreSettings.watch();
        expect("a layer drawn by nearest sample, as an old session is, shows its Pixels row with beta off", MoreSettings.named("layerPixels").isVisible());
        layer.getProcessingSettings().setSampling(org.helioviewer.jhv.image.ImageProcessingSettings.Sampling.BlockMean);
        InterfaceMode.setSimplified(true);
        expect("the whole-movie section holds its filters", buttonTexts(movie).contains("Apply"));
        AbstractButton scale = (AbstractButton) MoreSettings.named("projectionJhvScale");
        Dispatch.Result r = Dispatch.invoke("viewSet", new JSONObject().put("jhv_scale", true));
        MoreSettings.watch();
        expect("a script can use a beta feature with beta off, and its control then shows " + (r.ok() ? "" : r.message()), Display.isJhvScale() && scale.isVisible());
        Display.setJhvScale(false);
        tiff();
        InterfaceMode.setBeta(true);
        expect("the mode reads Simplified + Beta", "Simplified + Beta".equals(InterfaceMode.label()));
        InterfaceMode.setBeta(false);
    }
}
