package org.helioviewer.jhv.gui.registry;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;

import javax.swing.KeyStroke;

import org.helioviewer.jhv.app.Platform;

/** A keystroke as a person reads it: Cmd+K as the symbols on a Mac, Ctrl+K elsewhere. */
public final class Shortcuts {

    public static String text(KeyStroke ks) {
        return text(KeyBinding.unsided(ks));
    }

    public static String text(KeyBinding kb) {
        int m = kb.modifiers();
        int s = kb.sides();
        String key = KeyEvent.getKeyText(kb.keyCode());
        if (Platform.isMacOS()) {
            return modMac(m, s, InputEvent.CTRL_DOWN_MASK, ModifierSides.CTRL_LEFT, ModifierSides.CTRL_RIGHT, "⌃")
                    + modMac(m, s, InputEvent.ALT_DOWN_MASK, ModifierSides.ALT_LEFT, ModifierSides.ALT_RIGHT, "⌥")
                    + modMac(m, s, InputEvent.SHIFT_DOWN_MASK, ModifierSides.SHIFT_LEFT, ModifierSides.SHIFT_RIGHT, "⇧")
                    + modMac(m, s, InputEvent.META_DOWN_MASK, ModifierSides.META_LEFT, ModifierSides.META_RIGHT, "⌘")
                    + key;
        }
        StringBuilder sb = new StringBuilder();
        appendOther(sb, m, s, InputEvent.CTRL_DOWN_MASK, ModifierSides.CTRL_LEFT, ModifierSides.CTRL_RIGHT, "Ctrl+");
        appendOther(sb, m, s, InputEvent.ALT_DOWN_MASK, ModifierSides.ALT_LEFT, ModifierSides.ALT_RIGHT, "Alt+");
        appendOther(sb, m, s, InputEvent.SHIFT_DOWN_MASK, ModifierSides.SHIFT_LEFT, ModifierSides.SHIFT_RIGHT, "Shift+");
        appendOther(sb, m, s, InputEvent.META_DOWN_MASK, ModifierSides.META_LEFT, ModifierSides.META_RIGHT, "Meta+");
        return sb.append(key).toString();
    }

    private static String modMac(int mods, int sides, int modBit, int leftBit, int rightBit, String symbol) {
        if ((mods & modBit) == 0)
            return "";
        boolean l = (sides & leftBit) != 0;
        boolean r = (sides & rightBit) != 0;
        if (l && !r)
            return "L" + symbol;
        if (r && !l)
            return "R" + symbol;
        return symbol;
    }

    private static void appendOther(StringBuilder sb, int mods, int sides, int modBit, int leftBit, int rightBit, String label) {
        if ((mods & modBit) == 0)
            return;
        boolean l = (sides & leftBit) != 0;
        boolean r = (sides & rightBit) != 0;
        if (l && !r)
            sb.append('L');
        else if (r && !l)
            sb.append('R');
        sb.append(label);
    }

    private Shortcuts() {}
}
