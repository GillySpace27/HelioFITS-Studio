package org.helioviewer.jhv.gui.component;

import java.awt.Component;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import javax.annotation.Nullable;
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
 * <p>The Beta menu stands before Help and is only there while Beta Features is on.
 */
final class MenuModes implements Interfaces.LazyComponent {

    static final String SUBMENU = "Advanced";
    private static final int EVERY = 5; // ticks of the 10 Hz UITimer between looks for a setting that came into use

    /** Something lifted out of a menu, and where it stood when it was lifted. */
    private record Taken(Component component, int index) {}

    private static final class Arranged {
        final JMenu menu;
        final List<InterfaceMode.MenuEntry> entries;
        final JMenu advanced = new JMenu(SUBMENU);
        final JSeparator rule = new JPopupMenu.Separator();
        final List<Taken> taken = new ArrayList<>(); // in the order lifted: put back in reverse, each lands where it was

        Arranged(JMenu _menu, List<InterfaceMode.MenuEntry> _entries) {
            menu = _menu;
            entries = _entries;
            advanced.setToolTipText("The items of this menu the Simplified interface tucks away");
        }
    }

    private final List<Arranged> menus = new ArrayList<>();
    private final JMenu betaMenu = betaMenu();
    private boolean simplified = InterfaceMode.simplified();
    private boolean beta = InterfaceMode.beta();
    private int tick;

    /** Follow the mode from now on. Before the Help menu is added, so that Beta stands in front of it. */
    static void install(JMenuBar bar) {
        MenuModes modes = new MenuModes();
        bar.add(modes.betaMenu);
        modes.betaMenu.setVisible(modes.beta);
        InterfaceMode.addListener(modes::changed);
        UITimer.register(modes);
        modes.bar = bar;
    }

    private JMenuBar bar;

    private MenuModes() {}

    /** The menus this follows, found on first use: they are complete only once the menu bar is. */
    private List<Arranged> menus() {
        if (menus.isEmpty())
            for (int i = 0; i < bar.getMenuCount(); i++)
                if (bar.getMenu(i) instanceof JMenu menu && InterfaceMode.menus().get(menu.getText()) instanceof List<InterfaceMode.MenuEntry> entries)
                    menus.add(new Arranged(menu, entries));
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
        betaMenu.setVisible(beta);
        MorePanels.apply();
        MoreSettings.applyAll();
        ToolBar.syncInterfaceMode();
        arrange();
    }

    // A scene, a script or a shortcut can change a setting that is tucked away: bring it out.
    @Override
    public void lazyRepaint() {
        if (++tick % EVERY != 0 || !InterfaceMode.simplified() && beta)
            return;
        MoreSettings.watch();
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
            for (InterfaceMode.MenuEntry entry : a.entries) {
                Component c = locate(a, entry.item());
                if (c != null && !inUse(c, entry.usual()))
                    want.add(c);
            }
        List<Component> have = a.taken.stream().map(Taken::component).filter(c -> !(c instanceof JSeparator)).toList();
        if (new HashSet<>(have).equals(new HashSet<>(want)))
            return;

        JPopupMenu popup = a.menu.getPopupMenu();
        popup.remove(a.rule);
        popup.remove(a.advanced);
        for (Taken t : a.taken.reversed())
            popup.insert(t.component(), Math.min(t.index(), popup.getComponentCount()));
        a.taken.clear();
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
        if (popup.getComponentCount() > 0 && !(popup.getComponent(popup.getComponentCount() - 1) instanceof JSeparator))
            popup.add(a.rule);
        popup.add(a.advanced);
    }

    private static void lift(Arranged a, JPopupMenu popup, Component c) {
        int index = popup.getComponentIndex(c);
        a.taken.add(new Taken(c, index));
        popup.remove(index);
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
            JMenuItem item = new JMenuItem(b.title() + "...");
            item.setToolTipText(b.about());
            item.addActionListener(e -> show(b)); // api: none: points at a control, whose own command does the work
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
