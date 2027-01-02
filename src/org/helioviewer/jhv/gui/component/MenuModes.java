package org.helioviewer.jhv.gui.component;

import java.awt.Component;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import javax.annotation.Nullable;
import javax.swing.Action;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JSeparator;
import javax.swing.MenuSelectionManager;

import org.helioviewer.jhv.gui.ActionCatalog;
import org.helioviewer.jhv.gui.InterfaceMode;
import org.helioviewer.jhv.gui.Interfaces;
import org.helioviewer.jhv.gui.UITimer;
import org.helioviewer.jhv.gui.registry.ControlRegistry;
import org.helioviewer.jhv.gui.search.Tour;
import org.helioviewer.jhv.layers.Layers;

import org.json.JSONArray;

/**
 * The menu bar's part of the interface mode, and the one place that carries a change of mode to the
 * whole window.
 *
 * <p>In Simplified each menu's least-used items move into an Advanced submenu at its foot, so an item
 * is still in the menu it was always in, one step further. Moved, not hidden: a hidden menu item loses
 * its keyboard shortcut on a Mac (PanelKeys.menu found that out), and an item somebody knows by its
 * menu is still found there. In Advanced every item goes back to the place it came from.
 *
 * <p>With the quiet setting the Advanced submenus are not in the menus either. Their items are then on
 * no menu, so {@link CommandKeys} runs the shortcuts of those ({@link #offScreen}).
 *
 * <p>The Beta menu stands before Help and is only there while Beta Features is on. A beta feature that
 * is a menu item is hidden rather than moved: with beta off it is meant to be nowhere, and none has a
 * shortcut of its own to lose.
 */
public final class MenuModes implements Interfaces.LazyComponent {

    static final String SUBMENU = "Advanced";
    private static final String BETA_ITEM = "hfs.betaItem"; // on a beta feature's menu item: whether it is in use
    private static final int EVERY = 5; // ticks of the 10 Hz UITimer between looks for a setting that came into use

    /** Something lifted out of a menu, and where it stood when it was lifted. */
    private record Taken(Component component, int index) {}

    private static final class Arranged {
        final JMenu menu;
        boolean silent; // as last arranged: the submenu is not in the menu
        final JMenu advanced = new JMenu(SUBMENU);
        final JSeparator rule = new JPopupMenu.Separator();
        final List<Taken> taken = new ArrayList<>(); // in the order lifted: put back in reverse, each lands where it was

        Arranged(JMenu _menu) {
            menu = _menu;
            advanced.setToolTipText("The items of this menu the Simplified interface tucks away");
        }
    }

    private final List<Arranged> menus = new ArrayList<>();
    private final JMenu betaMenu = betaMenu();
    private static final AtomicReference<MenuModes> INSTALLED = new AtomicReference<>();
    private boolean simplified = InterfaceMode.simplified();
    private boolean beta = InterfaceMode.beta();
    private int tick;
    private boolean waiting; // a change came while a menu was open: finish it once that closes

    /** Follow the mode from now on. Before the Help menu is added, so that Beta stands in front of it. */
    static void install(JMenuBar bar) {
        MenuModes modes = new MenuModes();
        bar.add(modes.betaMenu);
        modes.betaMenu.setVisible(modes.beta);
        InterfaceMode.addListener(modes::changed);
        UITimer.register(modes);
        modes.bar = bar;
        modes.holdBeta();
        INSTALLED.set(modes);
    }

    /** Whether the command's menu item is on no menu now, so that no menu runs its shortcut. */
    static boolean offScreen(String id) {
        MenuModes modes = INSTALLED.get();
        if (modes != null && InterfaceMode.silent())
            for (Arranged a : modes.menus())
                if (a.silent)
                    for (Taken t : a.taken)
                        if (id.equals(t.component().getName()))
                            return true;
        return false;
    }

    /** The menu item with this command id or, for one that has none, this text, wherever the mode keeps it now; or null. */
    @Nullable
    public static Component item(String item) {
        MenuModes modes = INSTALLED.get();
        return modes == null ? null : modes.menus().stream().map(a -> locate(a, item)).filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    /** Whether hiding the command {@code id} does anything: it has an item of its own in a menu, or a toolbar button. */
    public static boolean canHide(String id) {
        MenuModes modes = INSTALLED.get();
        return modes != null && InterfaceMode.mayHide(id)
                && (item(id) != null || ToolBar.allTools().stream().anyMatch(t -> InterfaceMode.commandOf(t.id()).equals(id)));
    }

    /** Mark {@code item} as a beta feature's: "(beta)" in its text, and on screen only with Beta Features on, or while in use. */
    static void beta(JMenuItem item, BooleanSupplier inUse) {
        String text = item.getText();
        item.setText(text.endsWith("...") ? text.substring(0, text.length() - 3) + " (beta)..." : text + " (beta)");
        item.putClientProperty(BETA_ITEM, inUse);
    }

    /** Whether any layer leaves frames out: then the way to bring them back is on screen. */
    static boolean framesSkipped() {
        return Layers.getImageLayers().stream().anyMatch(l -> !l.getSkippedFrames().isEmpty());
    }

    /** Show or hide the beta features' menu items, and with them a rule that would be left at an end or beside another. */
    private void holdBeta() {
        for (int i = 0; i < bar.getMenuCount(); i++)
            if (bar.getMenu(i) instanceof JMenu menu && holdBeta(menu.getPopupMenu()))
                rules(menu.getPopupMenu());
        for (Arranged a : menus) // not menus(): at install the bar is not complete, and nothing has moved yet
            holdBeta(a.advanced.getPopupMenu());
    }

    private static boolean holdBeta(JPopupMenu popup) {
        boolean any = false;
        for (Component c : popup.getComponents())
            if (c instanceof JMenuItem item && item.getClientProperty(BETA_ITEM) instanceof BooleanSupplier inUse) {
                item.setVisible(InterfaceMode.beta() || inUse.getAsBoolean());
                any = true;
            }
        return any;
    }

    private static void rules(JPopupMenu popup) {
        Component last = null; // the rule waiting for something to stand above
        boolean above = false; // something visible since the last rule
        for (Component c : popup.getComponents())
            if (c instanceof JSeparator) {
                c.setVisible(false);
                if (above)
                    last = c;
                above = false;
            } else if (c.isVisible()) {
                if (last != null)
                    last.setVisible(true);
                last = null;
                above = true;
            }
    }

    private JMenuBar bar;

    private MenuModes() {}

    /** Menus made anew each time they open: Tools leaves out what is hidden itself, and a Mac's Window lists the windows. */
    private static final Set<String> REBUILT = Set.of("Tools", "Window");

    /** The menus this follows, found on first use: they are complete only once the menu bar is. */
    private List<Arranged> menus() {
        if (menus.isEmpty())
            for (int i = 0; i < bar.getMenuCount(); i++)
                if (bar.getMenu(i) instanceof JMenu menu && menu != betaMenu && !REBUILT.contains(menu.getText()))
                    menus.add(new Arranged(menu));
        return menus;
    }

    private void changed() {
        boolean switched = simplified != InterfaceMode.simplified() || beta != InterfaceMode.beta();
        simplified = InterfaceMode.simplified();
        beta = InterfaceMode.beta();
        if (switched) {
            MorePanels.startOver();
            MoreSettings.startOver();
        }
        waiting |= MenuSelectionManager.defaultManager().getSelectedPath().length != 0;
        betaMenu.setVisible(beta);
        MorePanels.apply();
        MoreSettings.applyAll();
        ToolBar.syncInterfaceMode();
        arrange();
        holdBeta();
    }

    // A scene, a script or a shortcut can change a setting that is tucked away: bring it out.
    @Override
    public void lazyRepaint() {
        if (++tick % EVERY != 0)
            return;
        boolean open = MenuSelectionManager.defaultManager().getSelectedPath().length != 0;
        if (waiting && !open) {
            waiting = false;
            changed();
        }
        if (!InterfaceMode.simplified() && beta)
            return;
        MoreSettings.watch();
        if (!InterfaceMode.beta() && !open)
            holdBeta();
        if (!InterfaceMode.simplified())
            return;
        MorePanels.apply();
        ToolBar.syncInterfaceMode();
        arrange();
    }

    /** Move what belongs in each Advanced submenu, and nothing when it is there already. Not while a menu is open. */
    void arrange() {
        if (MenuSelectionManager.defaultManager().getSelectedPath().length == 0)
            menus().forEach(MenuModes::arrange);
    }

    private static void arrange(Arranged a) {
        List<Component> want = new ArrayList<>();
        if (InterfaceMode.simplified())
            for (JMenu in : new JMenu[]{a.menu, a.advanced})
                for (Component c : in.getMenuComponents())
                    if (c != a.advanced && c instanceof JMenuItem item && tucked(item))
                        want.add(c);
        boolean silent = InterfaceMode.silent();
        List<Component> have = a.taken.stream().map(Taken::component).filter(c -> !(c instanceof JSeparator)).toList();
        if (new HashSet<>(have).equals(new HashSet<>(want)) && a.silent == silent)
            return;
        a.silent = silent;

        JPopupMenu popup = a.menu.getPopupMenu();
        popup.remove(a.rule);
        popup.remove(a.advanced);
        for (Taken t : a.taken.reversed())
            popup.insert(t.component(), Math.min(t.index(), popup.getComponentCount()));
        a.taken.clear();
        a.menu.setVisible(true);
        if (want.isEmpty())
            return;

        for (Component c : popup.getComponents()) // in menu order, whatever the order of the list
            if (want.contains(c)) {
                lift(a, popup, c);
                a.advanced.add(c);
            }
        // A group that left whole leaves two rules back to back, or one at an end.
        boolean after = true; // the top edge counts as a rule
        for (Component c : popup.getComponents()) {
            boolean rule = c instanceof JSeparator;
            if (rule && after)
                lift(a, popup, c);
            after = rule || (after && rule);
        }
        if (silent) { // no submenu to stand below the last rule, and a menu with nothing left in it goes too
            if (popup.getComponentCount() > 0 && popup.getComponent(popup.getComponentCount() - 1) instanceof JSeparator last)
                lift(a, popup, last);
            a.menu.setVisible(popup.getComponentCount() > 0);
            return;
        }
        if (popup.getComponentCount() > 0 && !(popup.getComponent(popup.getComponentCount() - 1) instanceof JSeparator))
            popup.add(a.rule);
        popup.add(a.advanced);
    }

    private static void lift(Arranged a, JPopupMenu popup, Component c) {
        int index = popup.getComponentIndex(c);
        a.taken.add(new Taken(c, index));
        popup.remove(index);
    }

    private static boolean tucked(JMenuItem item) {
        String id = item.getName() != null && InterfaceMode.tucksItem(item.getName()) ? item.getName() : item.getText();
        return id != null && InterfaceMode.tucksItem(id) && !inUse(item, InterfaceMode.usual(id));
    }

    /** The item with this command id or, for one that has none, this text; in the menu or already in its Advanced. */
    @Nullable
    private static Component locate(Arranged a, String item) {
        for (Component c : a.menu.getMenuComponents())
            if (is(c, item))
                return c;
        for (Component c : a.advanced.getMenuComponents())
            if (is(c, item))
                return c;
        return null;
    }

    private static boolean is(Component c, String item) {
        return item.equals(c.getName()) || c instanceof JMenuItem i && item.equals(i.getText());
    }

    /** Whether the item says something other than usual, and so has to stay in sight. */
    private static boolean inUse(Component c, @Nullable Object usual) {
        if (usual instanceof Boolean b)
            return c instanceof JCheckBoxMenuItem box && box.getState() != b;
        if (usual instanceof JSONArray any && c instanceof JMenu choices)
            for (Component choice : choices.getMenuComponents())
                if (choice instanceof JMenuItem i && i.isSelected())
                    return !any.toList().contains(i.getText());
        return false;
    }

    // ---- the Beta menu -------------------------------------------------------------------------

    private static JMenu betaMenu() {
        JMenu menu = new JMenu("Beta");
        menu.setMnemonic(KeyEvent.VK_B);
        for (InterfaceMode.Beta b : InterfaceMode.betaFeatures()) {
            ActionCatalog.Entry command = ActionCatalog.get(b.id()); // a menu item: chosen here it does what it does there
            JMenuItem item = new JMenuItem(command == null ? b.title() + "..." : String.valueOf(command.action().getValue(Action.NAME)));
            item.setToolTipText(b.about());
            item.addActionListener(command == null ? e -> show(b) : command.action()); // api: none: points at a control, or runs the command of its id
            menu.add(item);
        }
        menu.addSeparator();
        menu.add(feedback());
        JMenuItem off = new JMenuItem("Turn Off Beta Features");
        off.setToolTipText("Hide unfinished features. One that is in use stays on screen.");
        off.addActionListener(e -> InterfaceMode.setBeta(false)); // api: betaFeatures
        menu.add(off);
        return menu;
    }

    /** Help's Send Feedback a second time, without the name that finds the first. */
    private static JMenuItem feedback() {
        ActionCatalog.Entry entry = ActionCatalog.get("sendFeedback");
        JMenuItem item = new JMenuItem("Send Feedback...");
        if (entry != null)
            item.addActionListener(entry.action()); // api: sendFeedback
        return item;
    }

    /** Open the panel the feature lives in, wherever that is, and point at its control. */
    private static void show(InterfaceMode.Beta b) {
        ControlRegistry.Entry control = ControlRegistry.get(b.id());
        Tour.spotlight(b.id(), control == null ? null : control.reveal(), b.title() + " (beta)", b.about() + ".");
    }
}
