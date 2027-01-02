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
    private static final String TICK = "hfs.tick"; // on a tick box or a radio item: whether it is on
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
            menu.addMenuListener(new javax.swing.event.MenuListener() {
                @Override
                public void menuSelected(javax.swing.event.MenuEvent e) {
                    refreshTicks(Arranged.this);
                }

                @Override public void menuDeselected(javax.swing.event.MenuEvent e) {}
                @Override public void menuCanceled(javax.swing.event.MenuEvent e) {}
            });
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

    /** Whether the command has no menu item, or one that is on no menu now, so that no menu runs its shortcut. */
    static boolean offScreen(String id) {
        ActionCatalog.Entry e = ActionCatalog.get(id);
        return INSTALLED.get() != null && e != null && !carries(e.action());
    }

    /** Whether an item in the menu bar runs {@code action}, and so carries its shortcut. The Tools menu's items press buttons instead. */
    static boolean carries(Action action) {
        MenuModes modes = INSTALLED.get();
        return modes != null && carries(modes.bar, action);
    }

    private static boolean carries(javax.swing.MenuElement in, Action action) {
        for (javax.swing.MenuElement m : in.getSubElements())
            if (m instanceof JMenuItem item && item.getAction() == action || carries(m, action))
                return true;
        return false;
    }

    /** The menu item with this command id or, for one that has none, this text, wherever the mode keeps it now; or null. */
    @Nullable
    public static Component item(String item) {
        MenuModes modes = INSTALLED.get();
        return modes == null ? null : modes.menus().stream().map(a -> locate(a, item)).filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    /** Whether hiding the command {@code id} does anything: it has an item of its own in a menu, a toolbar button, a sidebar section or a row in a panel. */
    public static boolean canHide(String id) {
        MenuModes modes = INSTALLED.get();
        return modes != null && InterfaceMode.mayHide(id)
                && (item(id) != null || ToolBar.allTools().stream().anyMatch(t -> InterfaceMode.commandOf(t.id()).equals(id))
                || MorePanels.holds(id) || MoreSettings.holds(id) || InterfaceMode.rows().values().stream().anyMatch(r -> r.rows().contains(id))); // a layer's rows are built with the layer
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

    /** Made anew each time it opens, and leaves out what is hidden itself. */
    private static final String REBUILT = "Tools";

    /** The menus this follows, found on first use: they are complete only once the menu bar is. */
    private List<Arranged> menus() {
        if (menus.isEmpty())
            for (int i = 0; i < bar.getMenuCount(); i++)
                if (bar.getMenu(i) instanceof JMenu menu && menu != betaMenu && !REBUILT.equals(menu.getText()))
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
        if (MenuSelectionManager.defaultManager().getSelectedPath().length != 0)
            return;
        refreshTicks(); // what is in use is read from them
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

        restore(a);
        JPopupMenu popup = a.menu.getPopupMenu();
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

    /** The menu as it was built: every item in its own place and no Advanced. */
    private static void restore(Arranged a) {
        JPopupMenu popup = a.menu.getPopupMenu();
        popup.remove(a.rule);
        popup.remove(a.advanced);
        for (Taken t : a.taken.reversed())
            popup.insert(t.component(), Math.min(t.index(), popup.getComponentCount()));
        a.taken.clear();
        a.menu.setVisible(true);
    }

    /**
     * {@code menu} is opening and {@code list} makes its tail anew (a Mac's Window lists the windows): that
     * is done on the menu as it was built, so that places are remembered right and Advanced still comes last.
     */
    static void relist(JMenu menu, Runnable list) {
        MenuModes modes = INSTALLED.get();
        Arranged a = modes == null ? null : modes.menus().stream().filter(m -> m.menu == menu).findFirst().orElse(null);
        if (a != null)
            restore(a);
        list.run();
        if (a != null)
            arrange(a);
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

    /** {@code item} shows whether {@code on}: read again whenever its menu opens, and by {@link #refreshTicks}. */
    static void ticks(JMenuItem item, BooleanSupplier on) {
        item.putClientProperty(TICK, on);
        item.setSelected(on.getAsBoolean());
    }

    /** A setting was changed by something else than its menu item: tick the menus as things are. */
    public static void refreshTicks() {
        MenuModes modes = INSTALLED.get();
        if (modes != null)
            modes.menus().forEach(MenuModes::refreshTicks);
    }

    private static void refreshTicks(Arranged a) {
        refreshTicks(a.menu);
        refreshTicks(a.advanced); // also while it is in no menu
    }

    private static void refreshTicks(JMenu menu) {
        for (Component c : menu.getMenuComponents())
            if (c instanceof JMenu inner)
                refreshTicks(inner);
            else if (c instanceof JMenuItem item && item.getClientProperty(TICK) instanceof BooleanSupplier on && item.isSelected() != on.getAsBoolean())
                item.setSelected(on.getAsBoolean());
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
