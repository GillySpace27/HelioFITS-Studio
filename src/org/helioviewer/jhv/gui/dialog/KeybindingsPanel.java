package org.helioviewer.jhv.gui.dialog;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;

import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.display.interaction.CanvasKeys;
import org.helioviewer.jhv.gui.ActionCatalog;
import org.helioviewer.jhv.gui.DesktopIntegration;
import org.helioviewer.jhv.gui.InterfaceMode;
import org.helioviewer.jhv.gui.component.MenuModes;
import org.helioviewer.jhv.gui.registry.ControlRegistry;
import org.helioviewer.jhv.gui.registry.KeyBindings;
import org.helioviewer.jhv.gui.registry.SetValues;
import org.helioviewer.jhv.gui.registry.Shortcuts;
import org.helioviewer.jhv.gui.search.ControlIndex;

/**
 * Settings > Keybindings: every catalogued command with its keybinding. Search by name, change
 * a keybinding, remove it, or put it back to the default; a clash with another command or with the
 * system is refused with the reason. Changes apply at once (see {@link KeyBindings}).
 *
 * <p>The last column says what the Simplified interface hides, and a tick changes that for one command:
 * its menu item, its toolbar button, its section or its row in a panel (see {@link InterfaceMode#setTucked}).
 *
 * <p>A control that no single press suits is listed for that box, and says N/A or Set a value... where the
 * keybinding would be. Set a Value... makes a row that puts one setting at one value, as many as the person
 * likes (see {@link SetValues}).
 *
 * <p>A keybinding is chosen with the modifier boxes and a key list rather than by pressing it: on a
 * Mac the menu bar can take a key combination before this window sees it, and pressing Cmd+Q to
 * record it would quit.
 */
@SuppressWarnings("serial")
public final class KeybindingsPanel extends JPanel {

    /** {@code set} is a "Set ... to" row the person made. */
    private record Row(String id, String title, String where, boolean set) {}

    private static final String[] KEYS = keyNames();

    private final List<Row> all = new ArrayList<>();
    private final List<Row> shown = new ArrayList<>();
    private final JTextField filter = new JTextField();
    private final JLabel status = new JLabel(" ");
    private final JCheckBox onlyHidden = new JCheckBox("Only hidden");
    private final JCheckBox quiet = new JCheckBox("Quiet: in Simplified, leave out the + more rows, the Advanced menus and the hidden buttons in More too");
    private static final int KEY = 2;
    private static final int HIDE = 3;
    private final AbstractTableModel model = new AbstractTableModel() {
        @Override public int getRowCount() { return shown.size(); }
        @Override public int getColumnCount() { return 4; }
        @Override public Class<?> getColumnClass(int c) { return c == HIDE ? Boolean.class : Object.class; }
        @Override public boolean isCellEditable(int r, int c) { return c == HIDE && MenuModes.canHide(shown.get(r).id()); }
        @Override public String getColumnName(int c) { return switch (c) { case 0 -> "Command"; case 1 -> "Where"; case HIDE -> "Hide in Simplified"; default -> "Keybinding"; }; }
        @Override public void setValueAt(Object value, int r, int c) { // api: simplifiedSet.hide
            if (c == HIDE)
                hide(shown.get(r), Boolean.TRUE.equals(value));
        }
        @Override public Object getValueAt(int r, int c) {
            Row row = shown.get(r);
            return switch (c) {
                case 0 -> row.title();
                case 1 -> row.where();
                case HIDE -> InterfaceMode.tucks(row.id());
                default -> text(row.id());
            };
        }
    };
    private final JTable table = new JTable(model) {
        @Override
        public String getToolTipText(java.awt.event.MouseEvent e) {
            int r = rowAtPoint(e.getPoint());
            if (r < 0)
                return super.getToolTipText(e);
            return switch (columnAtPoint(e.getPoint())) {
                case HIDE -> hideTip(shown.get(r));
                case KEY -> keyTip(shown.get(r));
                default -> super.getToolTipText(e);
            };
        }
    };

    public KeybindingsPanel() {
        super(new BorderLayout(0, 6));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        listAll();
        filter.setToolTipText("Type part of a command name, its menu or its keybinding");
        filter.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { refilter(); }
            @Override public void removeUpdate(DocumentEvent e) { refilter(); }
            @Override public void changedUpdate(DocumentEvent e) { refilter(); }
        });
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(table.getRowHeight() + 2);
        table.getColumnModel().getColumn(0).setPreferredWidth(240);
        table.getColumnModel().getColumn(1).setPreferredWidth(160);
        table.getColumnModel().getColumn(2).setPreferredWidth(120);
        table.getColumnModel().getColumn(HIDE).setPreferredWidth(110);
        javax.swing.table.TableCellRenderer tick = table.getDefaultRenderer(Boolean.class);
        javax.swing.table.TableCellRenderer none = new javax.swing.table.DefaultTableCellRenderer();
        table.getColumnModel().getColumn(HIDE).setCellRenderer((t, value, selected, focus, r, c) -> // no box where there is nothing to tick
                t.isCellEditable(r, c) ? tick.getTableCellRendererComponent(t, value, selected, focus, r, c)
                        : none.getTableCellRendererComponent(t, "", selected, focus, r, c));
        table.getColumnModel().getColumn(KEY).setCellRenderer(new javax.swing.table.DefaultTableCellRenderer() {
            @Override
            public java.awt.Component getTableCellRendererComponent(JTable t, Object value, boolean selected, boolean focus, int r, int c) {
                java.awt.Component cell = super.getTableCellRendererComponent(t, value, selected, focus, r, c);
                cell.setEnabled(KeyBindings.noKey(shown.get(r).id()) == null); // greyed: there is no key to give it
                return cell;
            }
        });
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2 && table.columnAtPoint(e.getPoint()) != HIDE)
                    change();
            }
        });

        JButton changeBtn = button("Change...", "Choose a new keybinding for the selected command", this::change);
        JButton removeBtn = button("Remove", "Give the selected command no keybinding, or take out a row you made with Set a Value", this::remove);
        JButton valueBtn = button("Set a Value...", "Make a key that puts one setting at one value, such as Blend at 50%. A setting can have several", () -> setValue(null));
        JButton resetBtn = button("Reset", "Back to the keybinding the program came with, and to whether it is hidden", () -> {
            Row r = selected();
            if (r != null) {
                KeyBindings.reset(r.id());
                InterfaceMode.resetTucked(r.id());
                done("Reset " + r.title() + ".");
            }
        });
        JButton resetAllBtn = button("Reset All...", "Put every keybinding, or every choice of what is hidden, back to the default", this::resetAll);

        JButton canvasBtn = button("Canvas keys...", "The bare keys the picture answers to while it has focus: W A S D Q E turn the scene, [ and ] zoom, comma and period warp, apostrophe and semicolon crop, G shows or hides the grid, R resets the view and fits the zoom, / puts zoom, warp and crop back as last saved (or to their defaults)", this::canvasKeys);

        JPanel top = new JPanel(new BorderLayout(6, 0));
        top.add(new JLabel("Search:"), BorderLayout.LINE_START);
        top.add(filter, BorderLayout.CENTER);
        onlyHidden.setToolTipText("List only what the Simplified interface hides");
        onlyHidden.addActionListener(e -> refilter()); // api: none: filters this table
        top.add(onlyHidden, BorderLayout.LINE_END);
        quiet.setToolTipText("The footer's Hidden controls, Search Controls and this table still reach everything, and shortcuts keep working");
        quiet.setSelected(InterfaceMode.quiet());
        quiet.addActionListener(e -> InterfaceMode.setQuiet(quiet.isSelected())); // api: quietInterface
        InterfaceMode.addListener(() -> { // the footer, a command or imported preferences may have changed either
            quiet.setSelected(InterfaceMode.quiet());
            table.repaint();
        });
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
        buttons.add(changeBtn);
        buttons.add(removeBtn);
        buttons.add(resetBtn);
        buttons.add(resetAllBtn);
        buttons.add(valueBtn);
        buttons.add(canvasBtn);
        JPanel bottom = new JPanel(new GridLayout(3, 1, 0, 4));
        bottom.add(quiet);
        bottom.add(buttons);
        bottom.add(status);
        add(top, BorderLayout.PAGE_START);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(bottom, BorderLayout.PAGE_END);
        setPreferredSize(new Dimension(640, 420));
        refilter();
    }

    /** Everything the table can show: the commands, the controls that have none, and the person's own rows. */
    private void listAll() {
        all.clear();
        for (SetValues.Entry e : SetValues.entries())
            all.add(new Row(e.id(), e.title(), e.setting().where, true));
        for (ControlRegistry.Entry e : ControlRegistry.all())
            if (e.keyless())
                all.add(new Row(e.id(), e.title(), e.where(), false));
            else if (e.kind() == ControlRegistry.Kind.COMMAND && ActionCatalog.get(e.id()) != null && !e.command().needsArguments()) {
                String where = ActionCatalog.get(e.id()).menuPath();
                int slash = where.lastIndexOf('/');
                all.add(new Row(e.id(), e.title(), where.isEmpty() ? "" : slash > 0 ? where.substring(0, slash).replace("/", " > ") : "Menu", false));
            }
    }

    /** Only what Simplified hides, with nothing else narrowing the list. */
    void showOnlyHidden() {
        filter.setText("");
        onlyHidden.setSelected(true);
        refilter();
        status.setText(InterfaceMode.simplified() ? "Untick a command to bring it back." : "The Advanced interface shows every one of these. Untick one to keep it in Simplified too.");
    }

    private void hide(Row r, boolean on) {
        String problem = InterfaceMode.setTucked(r.id(), on);
        status.setText(problem != null ? problem : r.title() + (on ? " is hidden in Simplified." : " shows in Simplified.")
                + (InterfaceMode.simplified() ? "" : " This is the Advanced interface, which shows everything."));
        table.repaint(); // the row stays, unticked, until the list is asked for again: a slip is undone where it was made
    }

    private static String keyTip(Row r) {
        String why = KeyBindings.noKey(r.id());
        if (why != null)
            return why + (settable(r.id()) == null ? "" : ". Double-click to choose which value");
        return r.set() ? "Your own row: Remove takes it out" : null;
    }

    /** The setting that a control without a key can be given a value of, or null. */
    @Nullable
    private static SetValues.Setting settable(String id) {
        return ControlRegistry.get(id) instanceof ControlRegistry.Entry e && e.setValue() != null ? SetValues.setting(e.setValue()) : null;
    }

    private static String hideTip(Row r) {
        String id = r.id();
        if (r.set())
            return "Nothing to hide: it is only a key";
        if (!InterfaceMode.mayHide(id))
            return "Always on screen: it is a way back to what is hidden";
        if (!MenuModes.canHide(id))
            return "It has no menu item or button of its own to hide";
        return (InterfaceMode.tucks(id) ? "Hidden in the Simplified interface" : "On screen in the Simplified interface")
                + (InterfaceMode.isChosen(id) ? ", by your choice" : ", as the program came") + ". Search Controls and any keybinding work either way.";
    }

    private void resetAll() {
        JCheckBox keys = new JCheckBox("Every keybinding (and take out the Set to rows)", true);
        JCheckBox hidden = new JCheckBox("What Simplified hides", false);
        JPanel p = new JPanel(new GridLayout(0, 1, 0, 4));
        p.add(new JLabel("Put back to the default:"));
        p.add(keys);
        p.add(hidden);
        if (JOptionPane.showConfirmDialog(this, p, "Reset All", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION || !keys.isSelected() && !hidden.isSelected())
            return;
        if (keys.isSelected())
            KeyBindings.resetAll();
        if (hidden.isSelected())
            InterfaceMode.resetAllTucked();
        listAll();
        done(keys.isSelected() && hidden.isSelected() ? "Keybindings and hidden controls are back to the default."
                : keys.isSelected() ? "Every keybinding is back to the default." : "What Simplified hides is back to the default.");
    }

    /** The canvas keys: not accelerators (they are bare keys), so they have their own small table. */
    private void canvasKeys() {
        List<JComboBox<String>> combos = new ArrayList<>();
        JPanel grid = new JPanel(new GridLayout(0, 2, 8, 4));
        for (CanvasKeys.Cmd c : CanvasKeys.ALL) {
            JLabel label = new JLabel(c.title());
            label.setToolTipText(c.what());
            JComboBox<String> box = new JComboBox<>(prepend("none", c.withCmd() ? cmdKeys() : KEYS));
            box.setSelectedItem(CanvasKeys.text(CanvasKeys.key(c.id())));
            box.setToolTipText(c.what());
            grid.add(label);
            grid.add(box);
            combos.add(box);
        }
        JCheckBox invert = new JCheckBox("Invert pitch and yaw", CanvasKeys.invert());
        invert.setToolTipText("By default a key moves the near side of the scene the way a drag that way would: D to the right, W up");
        JSpinner rate = new JSpinner(new SpinnerNumberModel(CanvasKeys.degreesPerSecond(), 1, 360, 5));
        rate.setToolTipText("How fast a held key turns the scene; Shift held makes it five times faster, Option five times slower");
        String opt = org.helioviewer.jhv.app.Platform.isMacOS() ? "Option" : "Alt";
        JSpinner pan = new JSpinner(new SpinnerNumberModel(CanvasKeys.panPixelsPerSecond(), 1, 5000, 25));
        pan.setToolTipText(opt + " with the pitch and yaw keys (W A S D) pans the view with no mouse, this many screen pixels a second");
        JSpinner panFast = new JSpinner(new SpinnerNumberModel(CanvasKeys.panFast(), 1, 100, 1));
        panFast.setToolTipText("Pan rate factor with Shift held");
        JSpinner panFine = new JSpinner(new SpinnerNumberModel(CanvasKeys.panFine(), 0.01, 1, 0.05));
        panFine.setToolTipText("Pan rate factor with Ctrl held");
        JSpinner panRamp = new JSpinner(new SpinnerNumberModel(CanvasKeys.panRampSeconds(), 0, 10, 0.25));
        panRamp.setToolTipText("Seconds a held pan takes to reach full rate; 0 is no ramp");
        JCheckBox toolHold = new JCheckBox("Tool key: a tap keeps the tool, a hold only borrows it",
                "true".equals(org.helioviewer.jhv.app.Settings.getProperty(CanvasKeys.TOOL_MOMENTARY)));
        toolHold.setToolTipText("Off: each press of the Switch Tool key swaps Rotate and Pan. On: hold it to borrow the other tool until you let go");
        JPanel panRow = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
        panRow.add(new JLabel(opt + "+W A S D pan, pixels per second"));
        panRow.add(pan);
        panRow.add(new JLabel("Shift x"));
        panRow.add(panFast);
        panRow.add(new JLabel("Ctrl x"));
        panRow.add(panFine);
        panRow.add(new JLabel("Ramp s"));
        panRow.add(panRamp);
        JPanel extra = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
        extra.add(invert);
        extra.add(new JLabel("Degrees per second"));
        extra.add(rate);
        extra.add(new JLabel("Hold Shift: faster. Hold " + (org.helioviewer.jhv.app.Platform.isMacOS() ? "Option" : "Alt") + ": slower."));
        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.add(grid, BorderLayout.CENTER);
        JPanel below = new JPanel(new GridLayout(0, 1));
        below.add(extra);
        below.add(panRow);
        below.add(toolHold);
        p.add(below, BorderLayout.PAGE_END);
        if (JOptionPane.showConfirmDialog(this, p, "Canvas keys", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION)
            return;
        // Clear every binding first so a swap between two of them is not refused as a clash
        for (CanvasKeys.Cmd c : CanvasKeys.ALL)
            CanvasKeys.set(c.id(), -1);
        StringBuilder problems = new StringBuilder();
        for (int i = 0; i < CanvasKeys.ALL.size(); i++) {
            CanvasKeys.Cmd c = CanvasKeys.ALL.get(i);
            String name = (String) combos.get(i).getSelectedItem();
            int code = "none".equals(name) ? -1 : KeyBindings.keyCode(name);
            String problem = CanvasKeys.set(c.id(), code);
            if (problem != null) {
                CanvasKeys.set(c.id(), -1);
                problems.append(c.title()).append(": ").append(problem).append(' ');
            }
        }
        org.helioviewer.jhv.app.Settings.setProperty(CanvasKeys.INVERT, Boolean.toString(invert.isSelected()));
        org.helioviewer.jhv.app.Settings.setProperty(CanvasKeys.RATE, String.valueOf(((Number) rate.getValue()).doubleValue()));
        org.helioviewer.jhv.app.Settings.setProperty(CanvasKeys.TOOL_MOMENTARY, Boolean.toString(toolHold.isSelected()));
        org.helioviewer.jhv.app.Settings.setProperty(CanvasKeys.PAN_RATE, String.valueOf(((Number) pan.getValue()).doubleValue()));
        org.helioviewer.jhv.app.Settings.setProperty(CanvasKeys.PAN_FAST, String.valueOf(((Number) panFast.getValue()).doubleValue()));
        org.helioviewer.jhv.app.Settings.setProperty(CanvasKeys.PAN_FINE, String.valueOf(((Number) panFine.getValue()).doubleValue()));
        org.helioviewer.jhv.app.Settings.setProperty(CanvasKeys.PAN_RAMP, String.valueOf(((Number) panRamp.getValue()).doubleValue()));
        status.setText(problems.length() == 0 ? "Canvas keys saved." : problems.toString().strip());
    }

    /** The names a Cmd canvas key may take: the navigation keys only. */
    private static String[] cmdKeys() {
        List<String> out = new ArrayList<>();
        for (String k : KEYS)
            if (CanvasKeys.cmdKeyAllowed(KeyBindings.keyCode(k)))
                out.add(k);
        return out.toArray(new String[0]);
    }

    private static String[] prepend(String first, String[] rest) {
        String[] out = new String[rest.length + 1];
        out[0] = first;
        System.arraycopy(rest, 0, out, 1, rest.length);
        return out;
    }

    private static JButton button(String text, String tip, Runnable run) {
        JButton b = new JButton(text);
        b.setToolTipText(tip);
        b.addActionListener(e -> run.run());
        return b;
    }

    private static String text(String id) {
        if (KeyBindings.noKey(id) != null)
            return settable(id) == null ? "N/A" : "Set a value...";
        if (id.startsWith(SetValues.ID))
            return KeyBindings.currentBinding(id) instanceof org.helioviewer.jhv.gui.registry.KeyBinding own ? Shortcuts.text(own) : "(none yet)";
        org.helioviewer.jhv.gui.registry.KeyBinding kb = KeyBindings.currentBinding(id);
        return (kb == null ? "" : Shortcuts.text(kb)) + (KeyBindings.isCustom(id) ? (kb == null ? "(removed)" : " *") : "");
    }

    @Nullable
    private Row selected() {
        int i = table.getSelectedRow();
        return i < 0 ? null : shown.get(i);
    }

    private void refilter() {
        String q = filter.getText();
        shown.clear();
        for (Row r : all)
            if ((!onlyHidden.isSelected() || MenuModes.canHide(r.id()) && InterfaceMode.tucks(r.id())) && matches(q, r))
                shown.add(r);
        model.fireTableDataChanged();
    }

    private static boolean matches(String q, Row r) {
        return ControlIndex.matches(q, r.title(), r.where(), r.id()) || (!q.isBlank() && text(r.id()).toLowerCase().contains(q.strip().toLowerCase()));
    }

    private void done(String message) {
        int keep = table.getSelectedRow();
        refilter();
        if (keep >= 0 && keep < shown.size())
            table.setRowSelectionInterval(keep, keep);
        status.setText(message);
    }

    private static final String[] SIDE_CHOICES = {"Off", "Any", "Left", "Right"};

    private static JComboBox<String> sideCombo(@Nullable org.helioviewer.jhv.gui.registry.KeyBinding now, int modBit, int leftBit, int rightBit) {
        JComboBox<String> cb = new JComboBox<>(SIDE_CHOICES);
        if (now != null && (now.modifiers() & modBit) != 0) {
            int s = now.sides();
            if ((s & leftBit) != 0 && (s & rightBit) == 0)
                cb.setSelectedItem("Left");
            else if ((s & rightBit) != 0 && (s & leftBit) == 0)
                cb.setSelectedItem("Right");
            else
                cb.setSelectedItem("Any");
        }
        return cb;
    }

    private static void applySideChoice(JComboBox<String> cb, int mods, int sides, int modBit, int leftBit, int rightBit) {
        if ((mods & modBit) == 0) {
            cb.setSelectedItem("Off");
        } else if ((sides & leftBit) != 0 && (sides & rightBit) == 0) {
            cb.setSelectedItem("Left");
        } else if ((sides & rightBit) != 0 && (sides & leftBit) == 0) {
            cb.setSelectedItem("Right");
        } else {
            cb.setSelectedItem("Any");
        }
    }

    private static int choiceMod(JComboBox<String> cb, int modBit) {
        return "Off".equals(cb.getSelectedItem()) ? 0 : modBit;
    }

    private static int choiceSide(JComboBox<String> cb, int leftBit, int rightBit) {
        String sel = (String) cb.getSelectedItem();
        return "Left".equals(sel) ? leftBit : "Right".equals(sel) ? rightBit : 0;
    }

    private void change() {
        Row r = selected();
        if (r == null) {
            status.setText("Select a command first.");
            return;
        }
        String none = KeyBindings.noKey(r.id());
        if (none != null) {
            if (settable(r.id()) instanceof SetValues.Setting s)
                setValue(s);
            else
                status.setText(r.title() + " has no keybinding: " + none + ".");
            return;
        }
        org.helioviewer.jhv.gui.registry.KeyBinding now = KeyBindings.currentBinding(r.id());
        boolean mac = Platform.isMacOS();
        boolean menuIsMeta = (DesktopIntegration.menuShortcutMask & InputEvent.META_DOWN_MASK) != 0;
        int menuLeft = menuIsMeta ? org.helioviewer.jhv.gui.registry.ModifierSides.META_LEFT : org.helioviewer.jhv.gui.registry.ModifierSides.CTRL_LEFT;
        int menuRight = menuIsMeta ? org.helioviewer.jhv.gui.registry.ModifierSides.META_RIGHT : org.helioviewer.jhv.gui.registry.ModifierSides.CTRL_RIGHT;

        JComboBox<String> menu = sideCombo(now, DesktopIntegration.menuShortcutMask, menuLeft, menuRight);
        JComboBox<String> ctrl = sideCombo(now, InputEvent.CTRL_DOWN_MASK,
                org.helioviewer.jhv.gui.registry.ModifierSides.CTRL_LEFT, org.helioviewer.jhv.gui.registry.ModifierSides.CTRL_RIGHT);
        JComboBox<String> alt = sideCombo(now, InputEvent.ALT_DOWN_MASK,
                org.helioviewer.jhv.gui.registry.ModifierSides.ALT_LEFT, org.helioviewer.jhv.gui.registry.ModifierSides.ALT_RIGHT);
        JComboBox<String> shift = sideCombo(now, InputEvent.SHIFT_DOWN_MASK,
                org.helioviewer.jhv.gui.registry.ModifierSides.SHIFT_LEFT, org.helioviewer.jhv.gui.registry.ModifierSides.SHIFT_RIGHT);
        JComboBox<String> key = new JComboBox<>(KEYS);
        if (now != null)
            key.setSelectedItem(KeyBindings.keyName(now.keyCode()));

        JPanel grid = new JPanel(new GridLayout(0, 2, 6, 4));
        grid.add(new JLabel(mac ? "Cmd" : "Ctrl"));
        grid.add(menu);
        if (mac) {
            grid.add(new JLabel("Ctrl"));
            grid.add(ctrl);
        }
        grid.add(new JLabel(mac ? "Option" : "Alt"));
        grid.add(alt);
        grid.add(new JLabel("Shift"));
        grid.add(shift);
        grid.add(new JLabel("Key"));
        grid.add(key);

        javax.swing.JToggleButton capture = new javax.swing.JToggleButton("Press shortcut...");
        capture.setToolTipText("Click, then press your shortcut (records exact Left/Right modifier side)");
        java.awt.KeyEventDispatcher recorder = e -> {
            if (!capture.isSelected())
                return false;
            org.helioviewer.jhv.gui.registry.ModifierSides.onKey(e);
            if (e.getID() != KeyEvent.KEY_PRESSED)
                return false;
            int code = e.getKeyCode();
            if (code == KeyEvent.VK_SHIFT || code == KeyEvent.VK_CONTROL || code == KeyEvent.VK_ALT
                    || code == KeyEvent.VK_META || code == KeyEvent.VK_ALT_GRAPH || code == KeyEvent.VK_UNDEFINED)
                return false;
            String name = KeyBindings.keyName(code);
            boolean validKey = false;
            for (String k : KEYS) {
                if (k.equals(name)) {
                    validKey = true;
                    break;
                }
            }
            if (!validKey)
                return false;
            int mods = e.getModifiersEx() & org.helioviewer.jhv.gui.registry.ModifierSides.ALL_MODS;
            int sides = org.helioviewer.jhv.gui.registry.ModifierSides.activeSides(e);
            applySideChoice(menu, mods, sides, DesktopIntegration.menuShortcutMask, menuLeft, menuRight);
            if (mac)
                applySideChoice(ctrl, mods, sides, InputEvent.CTRL_DOWN_MASK,
                        org.helioviewer.jhv.gui.registry.ModifierSides.CTRL_LEFT, org.helioviewer.jhv.gui.registry.ModifierSides.CTRL_RIGHT);
            applySideChoice(alt, mods, sides, InputEvent.ALT_DOWN_MASK,
                    org.helioviewer.jhv.gui.registry.ModifierSides.ALT_LEFT, org.helioviewer.jhv.gui.registry.ModifierSides.ALT_RIGHT);
            applySideChoice(shift, mods, sides, InputEvent.SHIFT_DOWN_MASK,
                    org.helioviewer.jhv.gui.registry.ModifierSides.SHIFT_LEFT, org.helioviewer.jhv.gui.registry.ModifierSides.SHIFT_RIGHT);
            key.setSelectedItem(name);
            capture.setSelected(false);
            capture.setText("Press shortcut...");
            e.consume();
            return true;
        };
        // api: none: toggles the key-capture prompt label inside the modal keybinding editor
        capture.addActionListener(e -> capture.setText(capture.isSelected() ? "Listening... press keys" : "Press shortcut..."));

        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.add(grid, BorderLayout.CENTER);
        p.add(capture, BorderLayout.PAGE_END);

        java.awt.KeyboardFocusManager kfm = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager();
        kfm.addKeyEventDispatcher(recorder);
        int choice;
        try {
            choice = JOptionPane.showConfirmDialog(this, p, "Keybinding for " + r.title(), JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        } finally {
            kfm.removeKeyEventDispatcher(recorder);
        }
        if (choice != JOptionPane.OK_OPTION)
            return;

        int mods = choiceMod(menu, DesktopIntegration.menuShortcutMask)
                | (mac ? choiceMod(ctrl, InputEvent.CTRL_DOWN_MASK) : 0)
                | choiceMod(alt, InputEvent.ALT_DOWN_MASK)
                | choiceMod(shift, InputEvent.SHIFT_DOWN_MASK);
        int sides = choiceSide(menu, menuLeft, menuRight)
                | (mac ? choiceSide(ctrl, org.helioviewer.jhv.gui.registry.ModifierSides.CTRL_LEFT, org.helioviewer.jhv.gui.registry.ModifierSides.CTRL_RIGHT) : 0)
                | choiceSide(alt, org.helioviewer.jhv.gui.registry.ModifierSides.ALT_LEFT, org.helioviewer.jhv.gui.registry.ModifierSides.ALT_RIGHT)
                | choiceSide(shift, org.helioviewer.jhv.gui.registry.ModifierSides.SHIFT_LEFT, org.helioviewer.jhv.gui.registry.ModifierSides.SHIFT_RIGHT);
        org.helioviewer.jhv.gui.registry.KeyBinding kb = org.helioviewer.jhv.gui.registry.KeyBinding.of(
                KeyBindings.keyCode((String) key.getSelectedItem()), mods, sides);
        apply(kb, false);
    }

    private void remove() {
        Row r = selected();
        if (r != null && r.set()) {
            SetValues.remove(r.id());
            listAll();
            done("Took out " + r.title() + ".");
        } else
            apply(null, true);
    }

    /** Make a "Set ... to" row, then choose its key. {@code setting} is the one to start from, or null. */
    private void setValue(@Nullable SetValues.Setting setting) {
        JComboBox<SetValues.Setting> settings = new JComboBox<>(SetValues.settings().toArray(new SetValues.Setting[0]));
        settings.setToolTipText("What the key sets");
        JComboBox<String> value = new JComboBox<>();
        value.setToolTipText("The value the key puts it at");
        JLabel hint = new JLabel(" ");
        Runnable show = () -> {
            SetValues.Setting s = (SetValues.Setting) settings.getSelectedItem();
            List<String> choices = s.choices();
            value.setModel(new javax.swing.DefaultComboBoxModel<>(choices.stream().map(s::choice).toArray(String[]::new)));
            value.setEditable(choices.isEmpty());
            hint.setText(choices.isEmpty() ? s.hint() : " ");
        };
        settings.addActionListener(e -> show.run()); // api: none: what this dialog offers
        settings.setSelectedItem(setting != null ? setting : SetValues.settings().getFirst());
        show.run();
        JPanel grid = new JPanel(new GridLayout(0, 2, 6, 4));
        grid.add(new JLabel("Set"));
        grid.add(settings);
        grid.add(new JLabel("to"));
        grid.add(value);
        grid.add(new JLabel());
        grid.add(hint);
        while (JOptionPane.showConfirmDialog(this, grid, "Set a Value", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            SetValues.Setting s = (SetValues.Setting) settings.getSelectedItem();
            Object typed = value.isEditable() ? value.getEditor().getItem() : value.getSelectedIndex() < 0 ? "" : s.choices().get(value.getSelectedIndex());
            try {
                show(SetValues.add(s, String.valueOf(typed)));
                change();
                return;
            } catch (IllegalArgumentException refused) { // says what it takes; the dialog comes back as it was left
                hint.setText(refused.getMessage());
            }
        }
    }

    /** List the new row and select it, whatever the list was narrowed to. */
    private void show(SetValues.Entry e) {
        listAll();
        filter.setText("");
        onlyHidden.setSelected(false);
        refilter();
        for (int i = 0; i < shown.size(); i++)
            if (shown.get(i).id().equals(e.id())) {
                table.setRowSelectionInterval(i, i);
                table.scrollRectToVisible(table.getCellRect(i, 0, true));
            }
        status.setText(e.title() + " is in the list. Change... gives it a keybinding.");
    }

    private void apply(@Nullable org.helioviewer.jhv.gui.registry.KeyBinding kb, boolean remove) {
        Row r = selected();
        if (r == null) {
            status.setText("Select a command first.");
            return;
        }
        String problem = KeyBindings.setBinding(r.id(), remove ? null : kb);
        if (problem != null)
            status.setText(problem);
        else
            done(remove ? r.title() + " has no keybinding now." : r.title() + " is " + Shortcuts.text(kb) + ".");
    }

    private static String[] keyNames() {
        List<String> out = new ArrayList<>();
        for (char c = 'A'; c <= 'Z'; c++)
            out.add(String.valueOf(c));
        for (char c = '0'; c <= '9'; c++)
            out.add(String.valueOf(c));
        for (int i = 1; i <= 12; i++)
            out.add("F" + i);
        out.addAll(List.of("LEFT", "RIGHT", "UP", "DOWN", "MINUS", "EQUALS", "COMMA", "PERIOD", "SLASH", "BACK_SLASH", "OPEN_BRACKET",
                "CLOSE_BRACKET", "SEMICOLON", "QUOTE", "BACK_QUOTE", "SPACE", "ENTER", "TAB", "ESCAPE", "DELETE", "BACK_SPACE", "HOME", "END",
                "PAGE_UP", "PAGE_DOWN"));
        return out.toArray(new String[0]);
    }
}
