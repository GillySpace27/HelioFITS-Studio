package org.helioviewer.jhv.gui.component;

import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.JButton;
import javax.swing.KeyStroke;

import org.helioviewer.jhv.gui.registry.Shortcuts;

/** A toolbar tooltip carries its command's shortcut once, follows a rebinding and keeps up with new tip text. */
public final class ShortcutTipCheck {

    private static int failures;

    private static void check(String expected, JButton b, String what) {
        boolean ok = expected.equals(b.getToolTipText());
        System.out.println((ok ? "  ok   " : "  FAIL ") + what + (ok ? "" : ": " + b.getToolTipText()));
        if (!ok)
            failures++;
    }

    public static void main(String[] args) {
        KeyStroke first = KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK);
        KeyStroke second = KeyStroke.getKeyStroke(KeyEvent.VK_F5, 0);
        @SuppressWarnings("serial")
        Action action = new AbstractAction("x") {
            @Override
            public void actionPerformed(ActionEvent e) {}
        };
        action.putValue(Action.ACCELERATOR_KEY, first);
        JButton b = new JButton();
        b.setToolTipText("Zoom in");
        Runnable stop = ShortcutTip.follow(b, action);
        check("Zoom in (" + Shortcuts.text(first) + ")", b, "shortcut appended");
        action.putValue(Action.ACCELERATOR_KEY, second);
        check("Zoom in (" + Shortcuts.text(second) + ")", b, "rebinding replaces it, once");
        b.setToolTipText("Undo Zoom");
        check("Undo Zoom (" + Shortcuts.text(second) + ")", b, "new tip text keeps the shortcut");
        action.putValue(Action.ACCELERATOR_KEY, null);
        check("Undo Zoom", b, "unbound shows none");
        stop.run();
        action.putValue(Action.ACCELERATOR_KEY, first);
        check("Undo Zoom", b, "stopped follower is silent");
        System.exit(failures == 0 ? 0 : 1);
    }
}
