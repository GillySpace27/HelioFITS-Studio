package org.helioviewer.jhv.gui;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;

import javax.swing.AbstractAction;
import javax.swing.JComponent;

public final class ComponentUtils {

    private static final String HELD = "hfs.held";

    /**
     * Take a component off the screen, or give it back, on behalf of the interface mode (InterfaceMode).
     * Held, it stays hidden when {@link #setVisible} opens the section around it.
     */
    public static void hold(JComponent c, boolean held) {
        if (isHeld(c) == held)
            return;
        c.putClientProperty(HELD, held ? Boolean.TRUE : null);
        c.setVisible(!held);
        if (c.getParent() instanceof JComponent parent)
            parent.revalidate();
    }

    public static boolean isHeld(Component c) {
        return c instanceof JComponent jc && jc.getClientProperty(HELD) != null;
    }

    public static void setVisible(Component container, boolean visible) {
        setContentVisible(container, visible);
        container.setVisible(visible);
    }

    // A held component stays hidden, but what is in it follows, or it would come back empty when let go.
    private static void setContentVisible(Component container, boolean visible) {
        if (container instanceof Container cont)
            for (Component component : cont.getComponents()) {
                setContentVisible(component, visible);
                if (!visible || !isHeld(component))
                    component.setVisible(visible);
            }
    }

    public static void setEnabled(Component c, boolean enable) {
        com.jidesoft.swing.JideSwingUtilities.setEnabledRecursively(c, enable);
    }

    public static AbstractAction hideAction(Component component) {
        return new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                component.setVisible(false);
            }
        };
    }

    private ComponentUtils() {}
}
