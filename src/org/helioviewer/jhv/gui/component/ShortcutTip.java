package org.helioviewer.jhv.gui.component;

import java.beans.PropertyChangeListener;
import java.util.Objects;

import javax.annotation.Nullable;
import javax.swing.Action;
import javax.swing.JComponent;
import javax.swing.KeyStroke;

import org.helioviewer.jhv.gui.registry.Shortcuts;

/** A tooltip that ends with its command's keyboard shortcut, following a rebinding and any later tooltip text. */
final class ShortcutTip {

    /** Returns what stops the following; the Action outlives a rebuilt toolbar, so the caller must run it then. */
    static Runnable follow(JComponent comp, Action action) {
        String[] tip = {comp.getToolTipText(), null}; // the text without the shortcut, and what was last written here
        Runnable write = () -> {
            tip[1] = with(tip[0], action.getValue(Action.ACCELERATOR_KEY) instanceof KeyStroke ks ? ks : null);
            comp.setToolTipText(tip[1]);
        };
        PropertyChangeListener onTip = e -> {
            if (!Objects.equals(e.getNewValue(), tip[1])) { // someone else's new text, such as Undo naming its step
                tip[0] = (String) e.getNewValue();
                write.run();
            }
        };
        PropertyChangeListener onKey = e -> {
            if (Action.ACCELERATOR_KEY.equals(e.getPropertyName()))
                write.run();
        };
        write.run();
        comp.addPropertyChangeListener("ToolTipText", onTip);
        action.addPropertyChangeListener(onKey);
        return () -> {
            comp.removePropertyChangeListener("ToolTipText", onTip);
            action.removePropertyChangeListener(onKey);
        };
    }

    @Nullable
    private static String with(@Nullable String tip, @Nullable KeyStroke ks) {
        return tip == null || ks == null ? tip : tip + " (" + Shortcuts.text(ks) + ")";
    }

    private ShortcutTip() {}
}
