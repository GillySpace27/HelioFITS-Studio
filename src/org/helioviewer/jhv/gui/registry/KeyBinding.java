package org.helioviewer.jhv.gui.registry;

import java.awt.event.KeyEvent;

import javax.swing.KeyStroke;

/**
 * A keyboard shortcut consisting of an AWT {@link KeyStroke} plus optional left/right modifier
 * side requirements ({@link ModifierSides}).
 *
 * <p>When {@link #sides()} is {@code 0}, the binding is unsided (either left or right modifier
 * matches) and behaves identically to a plain {@link KeyStroke}. When non-zero, only the specified
 * physical modifier side(s) trigger the binding, allowing e.g. Left Option+1 and Right Option+1
 * to bind to different commands without clashing.
 */
public record KeyBinding(KeyStroke keyStroke, int sides) {

    public KeyBinding {
        java.util.Objects.requireNonNull(keyStroke, "keyStroke");
        sides = ModifierSides.normalize(keyStroke.getModifiers(), sides);
    }

    public static KeyBinding unsided(KeyStroke ks) {
        return new KeyBinding(ks, 0);
    }

    public static KeyBinding of(int keyCode, int modifiers, int sides) {
        int fullMods = (modifiers & ModifierSides.ALL_MODS) | ModifierSides.impliedModifiers(sides);
        return new KeyBinding(KeyStroke.getKeyStroke(keyCode, fullMods), sides);
    }

    public boolean isSided() {
        return sides != 0;
    }

    public int keyCode() {
        return keyStroke.getKeyCode();
    }

    public int modifiers() {
        return keyStroke.getModifiers() & ModifierSides.ALL_MODS;
    }

    /** True when {@code e} (with normalized key code {@code code} and active sides {@code heldSides}) triggers this binding. */
    public boolean matches(KeyEvent e, int code, int heldSides) {
        return !keyStroke.isOnKeyRelease()
                && keyStroke.getKeyCode() == code
                && ModifierSides.matches(e.getModifiersEx(), heldSides, keyStroke.getModifiers(), sides);
    }

    /** True when this binding and {@code other} can both match the same physical key press. */
    public boolean clashesWith(KeyBinding other) {
        return keyStroke.getKeyCode() == other.keyStroke.getKeyCode()
                && ModifierSides.overlaps(keyStroke.getModifiers(), sides, other.keyStroke.getModifiers(), other.sides);
    }
}
