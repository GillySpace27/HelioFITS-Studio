package org.helioviewer.jhv.gui.component;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;

import javax.annotation.Nullable;
import javax.swing.AbstractButton;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.SwingConstants;

import org.helioviewer.jhv.gui.ActionCatalog;
import org.helioviewer.jhv.gui.ComponentUtils;
import org.helioviewer.jhv.gui.InterfaceMode;

import com.formdev.flatlaf.FlatClientProperties;

/**
 * The settings of one panel that Simplified tucks away, and the "+ N more settings" row that opens them.
 *
 * <p>The components stay where they are in their panel and are only held invisible
 * ({@link ComponentUtils#hold}), so Advanced is the panel exactly as it was. A setting that is not at
 * its usual value stays on screen. That is asked again a few times a second, because a scene or a
 * script can change one, and it only ever adds: a row does not vanish under the pointer because its
 * slider came back to the default.
 *
 * <p>Beta features use the same hold, on the other switch ({@link #beta}).
 */
public final class MoreSettings {

    private static final String GROUP = "hfs.moreSettings"; // on a held component: its group
    private static final String CHOICE = "hfs.betaChoice"; // on a list: its beta choice
    private static final Set<MoreSettings> all = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private static final class Part {
        final String id; // its command, or its control where it has none: what the Keybindings Manager hides it by
        final BooleanSupplier inUse;
        final List<JComponent> components;
        final boolean beta; // an advanced row of a beta feature: also waits for Beta Features
        boolean used; // seen away from its usual value since the last switch

        Part(String _id, BooleanSupplier _inUse, List<JComponent> _components, boolean _beta) {
            id = _id;
            inUse = _inUse;
            components = _components;
            beta = _beta;
        }

        boolean offered() {
            return !beta || InterfaceMode.beta();
        }

        /** Away from the state it may be tucked away in: the one the person hid it in, or its usual value. */
        boolean away() {
            return InterfaceMode.usual(id) instanceof Boolean usual && ActionCatalog.state(id) instanceof Boolean on ? !on.equals(usual) : inUse.getAsBoolean();
        }

        boolean tucked() {
            return InterfaceMode.simplified() && InterfaceMode.tucksRow(id);
        }
    }

    @Nullable
    private final String id; // the group in interface-mode.json, or null for a beta feature
    private final List<Part> parts = new ArrayList<>();
    private final JButton row = new Row();

    /** Always live: a layer that is switched off greys its options, and the way to see the rest of them is not one. */
    @SuppressWarnings("serial")
    private static final class Row extends JButton {
        Row() {
            putClientProperty(FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON); // as Buttons.flat
            setRequestFocusEnabled(false);
        }

        @Override
        public void setEnabled(boolean enabled) {
            super.setEnabled(true);
        }
    }

    /** @param _id the group's id under "rows" in interface-mode.json; its open state is remembered under it */
    public MoreSettings(@Nullable String _id) {
        id = _id;
        row.setHorizontalAlignment(SwingConstants.LEADING);
        row.addActionListener(e -> InterfaceMode.keep(id, !InterfaceMode.isOpen(id))); // api: none: opens or closes rows whose controls name their own commands
        track(this, row); // the row's own reference keeps the group for as long as the panel
    }

    /** Track {@code c} as a beta feature's control: marked "(beta)", and on screen only with Beta Features on, or while in use. */
    public static void beta(BooleanSupplier inUse, AbstractButton c) {
        c.setText(c.getText() + " (beta)");
        betaPart(inUse, c);
    }

    /** The same for a feature of several controls: {@code c} holds them all, under a heading that says "(beta)". */
    public static void betaPart(BooleanSupplier inUse, JComponent c) {
        MoreSettings group = new MoreSettings(null);
        group.parts.add(new Part("", inUse, List.of(c), false));
        track(group, c);
        group.apply();
    }

    /** One choice of a list that is a beta feature. On no panel itself: shown or hidden like a control, it puts the choice in the list or takes it out. */
    @SuppressWarnings("serial")
    private static final class BetaChoice<T> extends JLabel {
        private final JComboBox<T> box;
        private final T choice;

        BetaChoice(JComboBox<T> _box, T _choice) {
            super(_choice + " (beta)");
            setName(_box.getName());
            box = _box;
            choice = _choice;
        }

        @Override
        public void setVisible(boolean visible) {
            if (visible && !isVisible())
                box.addItem(choice);
            else if (!visible && isVisible())
                box.removeItem(choice);
            super.setVisible(visible);
        }
    }

    /**
     * The same for the last choice of a list: marked "(beta)", and offered only with Beta Features on, or while in use.
     * The Beta menu points at the list, which has the feature's name. Whatever sets the list calls {@link #offer} first.
     */
    static <T> void betaChoice(BooleanSupplier inUse, JComboBox<T> box, T choice) {
        BetaChoice<T> entry = new BetaChoice<>(box, choice);
        box.putClientProperty(CHOICE, entry); // keeps it for as long as the list
        box.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list, choice.equals(value) ? entry.getText() : value, index, selected, focus);
            }
        });
        betaPart(inUse, entry);
    }

    /** {@code value} is about to be chosen in {@code box}, by a preset or a script perhaps: a list refuses what it does not hold. */
    static void offer(JComboBox<?> box, @Nullable Object value) {
        if (box.getClientProperty(CHOICE) instanceof BetaChoice<?> entry && entry.choice.equals(value))
            ComponentUtils.hold(entry, false);
    }

    private static void track(MoreSettings group, JComponent c) {
        c.putClientProperty(GROUP, group);
        all.add(group);
    }

    /**
     * One setting.
     *
     * @param id    its command, or its control's name in controls.json where it has none
     * @param inUse whether it is away from its usual value, so tucking it away would hide a reason
     *              the picture looks as it does
     */
    public MoreSettings add(String part, BooleanSupplier inUse, Component... components) {
        return add(false, part, inUse, components);
    }

    /** An advanced setting that belongs to a beta feature: with beta off it is not there, in Advanced either, unless in use. */
    public MoreSettings addBeta(String part, BooleanSupplier inUse, Component... components) {
        return add(true, part, inUse, components);
    }

    private MoreSettings add(boolean beta, String part, BooleanSupplier inUse, Component... components) {
        List<JComponent> held = new ArrayList<>();
        for (Component c : components)
            if (c instanceof JComponent jc) {
                jc.putClientProperty(GROUP, this);
                held.add(jc);
            }
        parts.add(new Part(part, inUse, held, beta));
        return this;
    }

    /**
     * {@code c} in a panel of its own, for a row its owner also shows and hides for reasons of its own:
     * hold the wrapper, and the two do not undo each other.
     */
    public static JPanel wrap(JComponent c) {
        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setOpaque(false);
        wrapper.add(c, BorderLayout.CENTER);
        return wrapper;
    }

    /** The row, for the foot of the panel. Call after the last {@link #add}. */
    public JButton row() {
        apply();
        return row;
    }

    /** The group's id in interface-mode.json, or null for a beta feature. */
    @Nullable
    String id() {
        return id;
    }

    /** Everything the group holds, its row aside, and beta rows only while they are offered. */
    List<JComponent> components() {
        return parts.stream().filter(Part::offered).flatMap(p -> p.components.stream()).toList();
    }

    /** Whether a panel has a setting that {@code part} stands for: for the Hide box. */
    static boolean holds(String part) {
        return !part.isEmpty() && groups().stream().anyMatch(g -> g.parts.stream().anyMatch(p -> p.id.equals(part)));
    }

    /** The component named {@code name} in any group, offered or not. */
    @Nullable
    static JComponent named(String name) {
        return groups().stream().flatMap(g -> g.parts.stream()).flatMap(p -> p.components.stream()).filter(c -> name.equals(c.getName())).findFirst().orElse(null);
    }

    private boolean isBeta() {
        return id == null;
    }

    /** Hold or show every part for the current mode. */
    private void apply() {
        boolean open = isBeta() ? InterfaceMode.beta() : !InterfaceMode.simplified() || InterfaceMode.isOpen(id);
        int hidden = 0;
        int tucked = 0;
        for (Part p : parts) {
            p.used |= p.away();
            if (p.tucked())
                tucked++;
            boolean show = ((open || !isBeta() && !p.tucked()) && p.offered()) || p.used;
            if (!show && p.offered())
                hidden++;
            for (JComponent c : p.components)
                ComponentUtils.hold(c, !show);
        }
        if (isBeta())
            return;
        row.setText(open ? "Fewer settings" : "+ " + hidden + " more setting" + (hidden == 1 ? "" : "s"));
        row.setToolTipText(open ? "Tuck the advanced settings of this panel away again"
                : "Show the advanced settings of this panel. They stay until you close them; a setting that is in use is always shown.");
        ComponentUtils.hold(row, !InterfaceMode.simplified() || tucked == 0 || (!open && (hidden == 0 || InterfaceMode.quiet()))); // open, it stays: it closes them again
    }

    /** The mode was switched: a setting back at its usual value may go. */
    static void startOver() {
        groups().forEach(g -> g.parts.forEach(p -> p.used = false));
    }

    static void applyAll() {
        groups().forEach(MoreSettings::apply);
        Palette.repackAll();
    }

    /** Bring out whatever has come into use since. */
    static void watch() {
        for (MoreSettings g : groups())
            for (Part p : g.parts)
                if (!p.used && p.away()) {
                    g.apply();
                    break;
                }
    }

    static List<MoreSettings> groups() {
        synchronized (all) {
            return new ArrayList<>(all);
        }
    }

    /**
     * Put the control named {@code name} on screen, whatever is holding it: its group is opened, its
     * panel shown. For a tour or a search about to point at it. True when that changed something.
     */
    public static boolean bringOut(Container root, String name) {
        boolean changed = ToolBar.bring(name);
        for (Component c = ActionCatalog.find(root, name); c != null; c = c.getParent()) {
            if (c instanceof CollapsiblePane pane)
                changed |= MorePanels.bring(pane);
            if (c instanceof JComponent jc && ComponentUtils.isHeld(jc) && jc.getClientProperty(GROUP) instanceof MoreSettings g && !g.isBeta()) {
                InterfaceMode.bring(g.id);
                changed = true;
            }
        }
        return changed;
    }
}
