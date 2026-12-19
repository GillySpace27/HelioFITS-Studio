package org.helioviewer.jhv.gui.registry;

import java.awt.GraphicsEnvironment;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;

import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.opengl.angle.MacAngleBridge;

/**
 * Tracks which physical side (left or right) of Ctrl, Alt/Option, Shift, and Meta/Cmd is held.
 *
 * <p>Swing's {@link javax.swing.KeyStroke} and {@link KeyEvent#getModifiersEx()} collapse left and
 * right modifiers into a single bit per modifier. This tracker combines AWT's
 * {@link KeyEvent#getKeyLocation()} on modifier presses/releases with macOS's live
 * {@code CGEventSourceFlagsState} hardware flags (when running interactively on macOS) so
 * sided bindings like Left Option+1 vs Right Option+1 work reliably even if a modifier was held
 * before Studio gained focus.
 */
public final class ModifierSides {

    public static final int CTRL_LEFT   = 1 << 0;
    public static final int CTRL_RIGHT  = 1 << 1;
    public static final int ALT_LEFT    = 1 << 2;
    public static final int ALT_RIGHT   = 1 << 3;
    public static final int SHIFT_LEFT  = 1 << 4;
    public static final int SHIFT_RIGHT = 1 << 5;
    public static final int META_LEFT   = 1 << 6;
    public static final int META_RIGHT  = 1 << 7;

    public static final int CTRL_MASK  = CTRL_LEFT | CTRL_RIGHT;
    public static final int ALT_MASK   = ALT_LEFT | ALT_RIGHT;
    public static final int SHIFT_MASK = SHIFT_LEFT | SHIFT_RIGHT;
    public static final int META_MASK  = META_LEFT | META_RIGHT;
    public static final int ALL_SIDES  = CTRL_MASK | ALT_MASK | SHIFT_MASK | META_MASK;

    public static final int ALL_MODS = InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK
            | InputEvent.SHIFT_DOWN_MASK | InputEvent.META_DOWN_MASK;

    // Final holder for guards.py non_final_static ratchet: [0] = tracked AWT sides, [1] = native probe enabled (1/0).
    private static final int[] STATE = {0, 1};

    private ModifierSides() {}

    /** Update tracked modifier-side bits from any KEY_PRESSED or KEY_RELEASED event. */
    public static void onKey(KeyEvent e) {
        int id = e.getID();
        if (id != KeyEvent.KEY_PRESSED && id != KeyEvent.KEY_RELEASED)
            return;
        int bit = sideBit(e.getKeyCode(), e.getKeyLocation());
        if (bit != 0) {
            if (id == KeyEvent.KEY_PRESSED)
                STATE[0] |= bit;
            else
                STATE[0] &= ~bit;
        }
        reconcileWithModifiers(e.getModifiersEx());
    }

    /** Clear all tracked sides (e.g. when the window loses focus). */
    public static void clear() {
        STATE[0] = 0;
    }

    /** For checks: force the tracked side bits explicitly. */
    public static void setTrackedForTest(int sides) {
        STATE[0] = sides & ALL_SIDES;
    }

    /**
     * Which physical modifier sides are active for {@code e}. Reconciles tracked AWT locations with
     * {@code e.getModifiersEx()} and, on interactive macOS, prefers the live CoreGraphics hardware
     * side bits for any modifier currently down in {@code e}.
     */
    public static int activeSides(KeyEvent e) {
        int mods = e.getModifiersEx() & ALL_MODS;
        int tracked = STATE[0];
        if (e.getID() == KeyEvent.KEY_PRESSED) {
            int selfBit = sideBit(e.getKeyCode(), e.getKeyLocation());
            if (selfBit != 0)
                tracked |= selfBit;
        }
        int nativeSides = queryMacSides();
        int out = 0;
        out |= resolveFamily(mods, InputEvent.CTRL_DOWN_MASK, CTRL_MASK, nativeSides, tracked);
        out |= resolveFamily(mods, InputEvent.ALT_DOWN_MASK, ALT_MASK, nativeSides, tracked);
        out |= resolveFamily(mods, InputEvent.SHIFT_DOWN_MASK, SHIFT_MASK, nativeSides, tracked);
        out |= resolveFamily(mods, InputEvent.META_DOWN_MASK, META_MASK, nativeSides, tracked);
        return out;
    }

    private static int resolveFamily(int mods, int modBit, int familyMask, int nativeSides, int tracked) {
        if ((mods & modBit) == 0)
            return 0;
        if (nativeSides >= 0) {
            int hw = nativeSides & familyMask;
            if (hw != 0)
                return hw;
        }
        return tracked & familyMask;
    }

    private static int queryMacSides() {
        if (STATE[1] == 0 || !Platform.isMacOS() || GraphicsEnvironment.isHeadless())
            return -1;
        try {
            int res = MacAngleBridge.modifierSides();
            if (res < 0)
                STATE[1] = 0;
            return res;
        } catch (LinkageError | RuntimeException e) {
            STATE[1] = 0;
            return -1;
        }
    }

    private static void reconcileWithModifiers(int modsEx) {
        if ((modsEx & InputEvent.CTRL_DOWN_MASK) == 0)
            STATE[0] &= ~CTRL_MASK;
        if ((modsEx & InputEvent.ALT_DOWN_MASK) == 0)
            STATE[0] &= ~ALT_MASK;
        if ((modsEx & InputEvent.SHIFT_DOWN_MASK) == 0)
            STATE[0] &= ~SHIFT_MASK;
        if ((modsEx & InputEvent.META_DOWN_MASK) == 0)
            STATE[0] &= ~META_MASK;
    }

    /** Side bit for a modifier key code and AWT key location, or 0 if not a sided modifier key. */
    public static int sideBit(int keyCode, int location) {
        boolean left = location == KeyEvent.KEY_LOCATION_LEFT;
        boolean right = location == KeyEvent.KEY_LOCATION_RIGHT;
        if (!left && !right)
            return 0;
        return switch (keyCode) {
            case KeyEvent.VK_CONTROL -> left ? CTRL_LEFT : CTRL_RIGHT;
            case KeyEvent.VK_ALT -> left ? ALT_LEFT : ALT_RIGHT;
            case KeyEvent.VK_SHIFT -> left ? SHIFT_LEFT : SHIFT_RIGHT;
            case KeyEvent.VK_META -> left ? META_LEFT : META_RIGHT;
            default -> 0;
        };
    }

    /** Normalize side bits against {@code mods}: drop bits for absent modifiers, collapse Left|Right to Any (0). */
    public static int normalize(int mods, int sides) {
        int out = 0;
        out |= normalizeFamily(mods, InputEvent.CTRL_DOWN_MASK, CTRL_MASK, sides);
        out |= normalizeFamily(mods, InputEvent.ALT_DOWN_MASK, ALT_MASK, sides);
        out |= normalizeFamily(mods, InputEvent.SHIFT_DOWN_MASK, SHIFT_MASK, sides);
        out |= normalizeFamily(mods, InputEvent.META_DOWN_MASK, META_MASK, sides);
        return out;
    }

    private static int normalizeFamily(int mods, int modBit, int familyMask, int sides) {
        if ((mods & modBit) == 0)
            return 0;
        int f = sides & familyMask;
        return f == familyMask ? 0 : f;
    }

    /** True when held unsided modifiers + held sides satisfy required unsided modifiers + required sides. */
    public static boolean matches(int heldMods, int heldSides, int reqMods, int reqSides) {
        if ((heldMods & ALL_MODS) != (reqMods & ALL_MODS))
            return false;
        if (reqSides == 0)
            return true;
        return familyMatches(heldSides, reqSides, CTRL_MASK)
                && familyMatches(heldSides, reqSides, ALT_MASK)
                && familyMatches(heldSides, reqSides, SHIFT_MASK)
                && familyMatches(heldSides, reqSides, META_MASK);
    }

    private static boolean familyMatches(int heldSides, int reqSides, int familyMask) {
        int req = reqSides & familyMask;
        return req == 0 || (heldSides & familyMask) == req;
    }

    /** True when two bindings with the same key code can both trigger on some physical key chord. */
    public static boolean overlaps(int modsA, int sidesA, int modsB, int sidesB) {
        if ((modsA & ALL_MODS) != (modsB & ALL_MODS))
            return false;
        return familyOverlaps(sidesA, sidesB, CTRL_MASK)
                && familyOverlaps(sidesA, sidesB, ALT_MASK)
                && familyOverlaps(sidesA, sidesB, SHIFT_MASK)
                && familyOverlaps(sidesA, sidesB, META_MASK);
    }

    private static boolean familyOverlaps(int sidesA, int sidesB, int familyMask) {
        int a = sidesA & familyMask;
        int b = sidesB & familyMask;
        return a == 0 || b == 0 || (a & b) != 0;
    }

    /** Unsided modifier mask implied by any side bits in {@code sides}. */
    public static int impliedModifiers(int sides) {
        int mods = 0;
        if ((sides & CTRL_MASK) != 0)
            mods |= InputEvent.CTRL_DOWN_MASK;
        if ((sides & ALT_MASK) != 0)
            mods |= InputEvent.ALT_DOWN_MASK;
        if ((sides & SHIFT_MASK) != 0)
            mods |= InputEvent.SHIFT_DOWN_MASK;
        if ((sides & META_MASK) != 0)
            mods |= InputEvent.META_DOWN_MASK;
        return mods;
    }
}
