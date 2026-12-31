package org.helioviewer.jhv.gui.status;

import java.awt.Cursor;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;

import org.helioviewer.jhv.display.interaction.CanvasKeys;
import org.helioviewer.jhv.gui.InterfaceMode;
import org.helioviewer.jhv.gui.UIGlobals;
import org.helioviewer.jhv.gui.component.MenuBar;
import org.helioviewer.jhv.gui.component.StatusPanel;

/**
 * Which interface this is, always in the footer: Simplified or Advanced, and Beta while beta features
 * are on. A click lists the choices, so the way to every control is two clicks from anywhere.
 */
@SuppressWarnings("serial")
public final class InterfaceModeChip extends StatusPanel.StatusPlugin {

    private String shown = "";

    public InterfaceModeChip() {
        this.setName("interfaceMode"); // tour target
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        UIGlobals.themed(this, c -> c.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(UIGlobals.separator(), 1, true), BorderFactory.createEmptyBorder(0, 6, 0, 6))));
        addMouseListener(new MouseAdapter() { // api: none: lists the two switches, whose items name their commands
            @Override
            public void mousePressed(MouseEvent e) {
                JPopupMenu menu = menu();
                menu.show(InterfaceModeChip.this, 0, -menu.getPreferredSize().height);
            }
        });
        InterfaceMode.addListener(this::update);
        update();
    }

    private void update() {
        String label = InterfaceMode.label();
        boolean first = shown.isEmpty();
        boolean same = label.equals(shown);
        shown = label;
        setText(label);
        setToolTipText(InterfaceMode.silent()
                ? "<html><b>Simplified</b>, quiet: the least-used controls are out of sight. Search Controls finds them, and so does Hidden controls here.<br>Click to change.</html>"
                : InterfaceMode.simplified()
                ? "<html><b>Simplified</b>: the least-used controls are tucked away, in each menu's Advanced, the toolbar's More, and the + rows of the panels.<br>Click to change.</html>"
                : "<html><b>Advanced</b>: every control is on screen.<br>Click to change.</html>");
        if (!first && !same) // said once on the picture too: the footer is easy to miss in the moment everything moves
            CanvasKeys.toast(label + " interface");
    }

    /** What a click on the chip lists. */
    public static JPopupMenu menu() {
        JPopupMenu menu = new JPopupMenu();
        ButtonGroup group = new ButtonGroup();
        for (boolean simplified : new boolean[]{true, false}) {
            JRadioButtonMenuItem item = new JRadioButtonMenuItem(simplified ? "Simplified: least-used controls tucked away" : "Advanced: every control on screen",
                    simplified == InterfaceMode.simplified());
            item.addActionListener(e -> InterfaceMode.setSimplified(simplified)); // api: simplifiedInterface
            group.add(item);
            menu.add(item);
        }
        JCheckBoxMenuItem quiet = new JCheckBoxMenuItem("Quiet: leave out the + rows and Advanced menus too", InterfaceMode.quiet());
        quiet.setEnabled(InterfaceMode.simplified());
        quiet.addActionListener(e -> InterfaceMode.setQuiet(quiet.isSelected())); // api: quietInterface
        menu.add(quiet);
        JMenuItem hidden = new JMenuItem("Hidden controls...");
        hidden.setToolTipText("What Simplified hides, in the Keybindings Manager: bring one back, or hide more");
        hidden.addActionListener(e -> MenuBar.openHiddenControls()); // api: hiddenControls
        menu.add(hidden);
        menu.addSeparator();
        JCheckBoxMenuItem beta = new JCheckBoxMenuItem("Beta features: show unfinished ones too", InterfaceMode.beta());
        beta.addActionListener(e -> InterfaceMode.setBeta(beta.isSelected())); // api: betaFeatures
        menu.add(beta);
        return menu;
    }
}
