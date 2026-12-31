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
        out.keySet().removeAll(List.of("ui.interfaceMode", "ui.betaFeatures", "ui.simplifiedKeeps"));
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

    public static void main(String[] args) throws Exception {
        // The Levels row needs java.desktop/sun.swing exported, as in ImageLayerFoldsCheck.
        if (System.getProperty("hfs.modeChild") == null) {
            List<String> cmd = new ArrayList<>(List.of(System.getProperty("java.home") + "/bin/java", "-Dhfs.modeChild=1",
                    "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir")));
            if (Boolean.getBoolean("java.awt.headless"))
                cmd.add("-Djava.awt.headless=true");
            cmd.addAll(org.helioviewer.jhv.app.JvmExports.flags());
            cmd.addAll(List.of("-cp", System.getProperty("java.class.path"), InterfaceModeCheck.class.getName()));
            System.exit(new ProcessBuilder(cmd).inheritIO().start().waitFor());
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

    private static void window(String uri) {
        org.helioviewer.jhv.gui.UIGlobals.setLaf();
        MainFrame.prepare().pack();
        Palette.restoreOpen();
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
        changed.keySet().removeIf(k -> k.startsWith("ui.section.") || k.startsWith("display.")); // the headers clicked and the values set above
        expect("and no stored layout was rewritten " + changed.keySet(), changed.isEmpty());
        expect("Advanced is one click on the footer and one on its name", new org.helioviewer.jhv.gui.status.InterfaceModeChip().getName().equals("interfaceMode")
                && all(MainFrame.get().getContentPane()).stream().anyMatch(c -> "interfaceMode".equals(c.getName())));
        for (String id : List.of("simplifiedInterface", "betaFeatures"))
            expect(id + " is a command, in the menu its description names", ActionCatalog.get(id) != null
                    && item(menu(bar, ActionCatalog.get(id).menuPath().split("/")[0]), id) instanceof JCheckBoxMenuItem);
        toolInUse();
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
                if (org.helioviewer.jhv.app.Platform.isMacOS() && entry.item().equals("Live Log...")) { // a Mac has it in Window, which nothing is tucked away from
                    JMenu window = menu(bar, "Window");
                    if (window == null || item(window, entry.item()) == null)
                        bad.add(entry.item() + " (not in the Window menu)");
                    continue;
                }
                int clicks = 1; // the menu
                Component c = item(menu, entry.item());
                if (c == null && advanced != null) {
                    clicks++;
                    c = item(advanced, entry.item());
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
        ((JCheckBoxMenuItem) density).setSelected(true);
        tick();
        expect("a ticked item leaves Advanced for its own place", item(view, "Show Pixel Density") == density && item((JMenu) item(view, "Advanced"), "Show Pixel Density") == null);
        ((JCheckBoxMenuItem) density).setSelected(false);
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
        InterfaceMode.setBeta(true);
        expect("the mode reads Simplified + Beta", "Simplified + Beta".equals(InterfaceMode.label()));
        InterfaceMode.setBeta(false);
    }
}
