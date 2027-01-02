package org.helioviewer.jhv.gui.registry;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import javax.annotation.Nullable;
import javax.swing.Action;
import javax.swing.KeyStroke;

import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.gui.ActionCatalog;
import org.helioviewer.jhv.gui.DesktopIntegration;

/**
 * The keyboard shortcut of every catalogued command: its default (the one its Action states) and
 * the person's own, kept in the settings as {@code keys.<command id>}. A changed shortcut is
 * applied live by setting the Action's accelerator, which the menu items that carry the Action
 * follow, so nothing restarts.
 *
 * <p>Stored value: empty (or not set) is the default; {@code none} is deliberately unbound; anything
 * else is a keystroke in the form of {@link KeyStroke#getKeyStroke(String)} with {@code menu}
 * standing for the platform's menu shortcut key (Cmd on a Mac, Ctrl elsewhere), so a settings file
 * moved between computers keeps its meaning.
 *
 * <p>Only commands in the {@link ActionCatalog} are managed. The keys a focused control handles
 * itself (J, K and L on the canvas, I and O on the time slider, arrows, Escape in dialogs) are not
 * commands and stay fixed; a shortcut therefore must carry a modifier, or be a function key, so it
 * can never shadow them.
 */
public final class KeyBindings {

    public static final String PREFIX = "keys.";
    /** Action property storing the full {@link KeyBinding} (including optional left/right modifier sides). */
    public static final String BINDING_KEY = "jhv.keyBinding";
    static final String NONE = "none";
    private static final int MODIFIERS = InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK | InputEvent.META_DOWN_MASK;

    /** Combinations the system or text editing owns, written as stored: never offered to a command. */
    private static final Set<String> RESERVED_ALL = Set.of("menu C", "menu X", "menu A", "menu V", "menu Z");
    private static final Set<String> RESERVED_MAC = Set.of("menu H", "menu SPACE", "menu TAB", "menu shift TAB", "menu Q", "menu M", "menu BACK_QUOTE");
    private static final Set<String> RESERVED_OTHER = Set.of("alt F4", "alt TAB", "ctrl alt DELETE", "ctrl shift ESCAPE");

    /**
     * Accelerators set in code outside the catalog, so not changeable here and not free to take (stored
     * form to what uses it). KeyBindingsCheck holds each to the Action that states it; a new one is
     * added here when it is added there.
     */
    static final Map<String, String> FIXED = Map.of("menu alt N", "New Timeline", "menu alt O", "Open Timeline");

    /** Commands whose key press would seem to do nothing, or could not say what it did, with the reason. */
    private static final Map<String, String> NO_KEY = Map.of("toggleHdrCanvas", "It takes effect the next time HelioFITS Studio starts, so a key press would seem to do nothing");

    private static final Map<String, KeyBinding> defaults = new LinkedHashMap<>(); // the map is the only state (guards.py ratchet)

    /** Read the binding currently carried on {@code action} (plain accelerator for unsided, BINDING_KEY for sided). */
    @Nullable
    public static KeyBinding fromAction(Action action) {
        if (action.getValue(Action.ACCELERATOR_KEY) instanceof KeyStroke ks)
            return KeyBinding.unsided(ks);
        return action.getValue(BINDING_KEY) instanceof KeyBinding kb ? kb : null;
    }

    /** Store {@code kb} on {@code action}. Unsided bindings live solely on ACCELERATOR_KEY; sided bindings live on BINDING_KEY so the OS menu bar never triggers on the wrong side. */
    public static void putOnAction(Action action, @Nullable KeyBinding kb) {
        if (kb != null && kb.isSided()) {
            action.putValue(BINDING_KEY, kb);
            action.putValue(Action.ACCELERATOR_KEY, null);
        } else {
            action.putValue(BINDING_KEY, null);
            action.putValue(Action.ACCELERATOR_KEY, kb == null ? null : kb.keyStroke());
        }
    }

    /**
     * Records every default, then applies the person's own shortcuts. Called once as the catalog is
     * built; a later call applies again and keeps the defaults it recorded.
     */
    public static synchronized void apply() {
        migratePanelKeys();
        for (ActionCatalog.Entry e : ActionCatalog.all()) {
            if (!defaults.containsKey(e.id()))
                defaults.put(e.id(), fromAction(e.action()));
            String stored = Settings.getProperty(PREFIX + e.id());
            if (stored == null || stored.isBlank()) {
                putOnAction(e.action(), defaults.get(e.id()));
                continue;
            }
            KeyBinding kb = stored.equals(NONE) ? null : decodeBinding(stored);
            if (!stored.equals(NONE) && kb == null)
                continue; // an unreadable value keeps the default
            putOnAction(e.action(), kb);
        }
    }

    private static final String PANEL_KEYS_VERSION = "keys.panelDefaults";

    /**
     * Migrate stored old Mac panel defaults ("alt N" and "alt shift N") so existing settings files
     * adopt the Left Option / Right Option defaults instead of staying pinned to the previous defaults.
     * Any custom user binding that differs from the old defaults is kept untouched.
     */
    private static void migratePanelKeys() {
        if ("3".equals(Settings.getProperty(PANEL_KEYS_VERSION)))
            return;
        if (Platform.isMacOS())
            for (boolean right : new boolean[]{false, true})
                for (int n = 0; n <= 9; n++) {
                    String id = n == 0 ? (right ? "foldRightPanelAll" : "foldLeftPanelAll") : (right ? "foldRightPanel" : "foldLeftPanel") + n;
                    String stored = Settings.getProperty(PREFIX + id);
                    if (("alt " + n).equals(stored) || ("alt shift " + n).equals(stored))
                        Settings.setProperty(PREFIX + id, "");
                }
        Settings.setProperty(PANEL_KEYS_VERSION, "3");
    }

    /** The full binding the command had before any of the person's changes, or null. */
    @Nullable
    public static synchronized KeyBinding defaultBindingFor(String id) {
        apply();
        return defaults.get(id);
    }

    /** The shortcut the command had before any of the person's changes, or null. */
    @Nullable
    public static synchronized KeyStroke defaultFor(String id) {
        KeyBinding kb = defaultBindingFor(id);
        return kb == null ? null : kb.keyStroke();
    }

    /** Why {@code id} has no key and can be given none, or null when it can. */
    @Nullable
    public static String noKey(String id) {
        return NO_KEY.containsKey(id) ? NO_KEY.get(id) : ControlRegistry.get(id) instanceof ControlRegistry.Entry e ? e.noKey() : null;
    }

    private static boolean isSetValue(String id) {
        return id.startsWith(SetValues.ID);
    }

    /** The full binding now in force, or null for none. A "Set ... to" entry's is read from its setting: it has no Action. */
    @Nullable
    public static KeyBinding currentBinding(String id) {
        if (isSetValue(id))
            return Settings.getProperty(PREFIX + id) instanceof String stored ? decodeBinding(stored) : null;
        ActionCatalog.Entry e = ActionCatalog.get(id);
        return e == null ? null : fromAction(e.action());
    }

    /** The shortcut now in force, or null for none. */
    @Nullable
    public static KeyStroke current(String id) {
        KeyBinding kb = currentBinding(id);
        return kb == null ? null : kb.keyStroke();
    }

    public static boolean isCustom(String id) {
        String stored = Settings.getProperty(PREFIX + id);
        return stored != null && !stored.isBlank();
    }

    /**
     * Gives {@code id} the unsided shortcut {@code ks} (null unbinds it). Returns why it was refused,
     * or null when it was applied and kept.
     */
    @Nullable
    public static synchronized String set(String id, @Nullable KeyStroke ks) {
        return setBinding(id, ks == null ? null : KeyBinding.unsided(ks));
    }

    /**
     * Gives {@code id} the binding {@code kb} (null unbinds it). Returns why it was refused, or null
     * when it was applied and kept.
     */
    @Nullable
    public static synchronized String setBinding(String id, @Nullable KeyBinding kb) {
        apply();
        ActionCatalog.Entry e = ActionCatalog.get(id);
        if (e == null && !(isSetValue(id) && SetValues.parse(id) != null))
            return "no command '" + id + "'";
        if (kb != null) {
            String problem = refusal(id, kb);
            if (problem != null)
                return problem;
        }
        if (e == null) {
            Settings.setProperty(PREFIX + id, kb == null ? NONE : encode(kb));
            return null;
        }
        putOnAction(e.action(), kb);
        KeyBinding def = defaults.get(id);
        boolean isDefault = kb == null ? def == null : kb.equals(def);
        Settings.setProperty(PREFIX + id, isDefault ? "" : kb == null ? NONE : encode(kb));
        return null;
    }

    /** Back to the default shortcut. A "Set ... to" entry the person made has none: it stays, with no key. */
    public static synchronized void reset(String id) {
        apply();
        if (isSetValue(id) && isCustom(id))
            Settings.setProperty(PREFIX + id, NONE);
        ActionCatalog.Entry e = ActionCatalog.get(id);
        if (e == null)
            return;
        putOnAction(e.action(), defaults.get(id));
        Settings.setProperty(PREFIX + id, "");
    }

    /** Every command's shortcut back to the default, and the "Set ... to" entries gone: the program came with none. */
    public static synchronized void resetAll() {
        apply();
        SetValues.entries().forEach(s -> SetValues.remove(s.id()));
        for (String id : defaults.keySet())
            if (isCustom(id))
                reset(id);
    }

    /** Why {@code ks} cannot be the shortcut of {@code id}, or null when it can. */
    @Nullable
    static String refusal(String id, KeyStroke ks) {
        return refusal(id, KeyBinding.unsided(ks));
    }

    /** Why {@code kb} cannot be the shortcut of {@code id}, or null when it can. */
    @Nullable
    public static String refusal(String id, KeyBinding kb) {
        if (noKey(id) instanceof String why)
            return why + ".";
        KeyStroke ks = kb.keyStroke();
        boolean functionKey = ks.getKeyCode() >= KeyEvent.VK_F1 && ks.getKeyCode() <= KeyEvent.VK_F12;
        if ((ks.getModifiers() & MODIFIERS) == 0 && !functionKey)
            return "A keybinding needs Ctrl, Alt or " + (Platform.isMacOS() ? "Cmd" : "Meta") + ", or to be a function key, so it cannot clash with the keys the canvas and the time slider use.";
        if (ks.getKeyCode() == KeyEvent.VK_UNDEFINED || ks.isOnKeyRelease() || isModifierKey(ks.getKeyCode()))
            return "Press a key together with the modifier.";
        String unsidedStored = encode(ks);
        Set<String> reserved = Platform.isMacOS() ? RESERVED_MAC : RESERVED_OTHER;
        KeyBinding ownDef = defaultBindingFor(id);
        if ((RESERVED_ALL.contains(unsidedStored) || reserved.contains(unsidedStored)) && (ownDef == null || !ks.equals(ownDef.keyStroke())))
            return Shortcuts.text(kb) + " is used by the system or by text editing.";
        if (FIXED.containsKey(unsidedStored))
            return Shortcuts.text(kb) + " is used by " + FIXED.get(unsidedStored) + ", which cannot be changed.";
        for (ActionCatalog.Entry other : ActionCatalog.all()) {
            if (other.id().equals(id))
                continue;
            KeyBinding otherKb = fromAction(other.action());
            if (otherKb != null && kb.clashesWith(otherKb))
                return Shortcuts.text(kb) + " clashes with " + ControlRegistry.get(other.id()).title() + " (" + Shortcuts.text(otherKb) + ").";
        }
        for (SetValues.Entry other : SetValues.entries())
            if (!other.id().equals(id) && currentBinding(other.id()) instanceof KeyBinding otherKb && kb.clashesWith(otherKb))
                return Shortcuts.text(kb) + " clashes with " + other.title() + " (" + Shortcuts.text(otherKb) + ").";
        return null;
    }

    private static boolean isModifierKey(int code) {
        return code == KeyEvent.VK_SHIFT || code == KeyEvent.VK_CONTROL || code == KeyEvent.VK_ALT || code == KeyEvent.VK_META
                || code == KeyEvent.VK_ALT_GRAPH;
    }

    /** An unsided keystroke as stored, the menu shortcut key written as {@code menu}. */
    public static String encode(KeyStroke ks) {
        return encode(KeyBinding.unsided(ks));
    }

    /** A binding as stored, with optional {@code l}/{@code r} side prefixes (e.g. {@code lalt 1}, {@code ralt 1}, {@code lmenu shift P}). */
    public static String encode(KeyBinding kb) {
        StringBuilder sb = new StringBuilder();
        int m = kb.modifiers();
        int s = kb.sides();
        int menu = DesktopIntegration.menuShortcutMask;
        boolean menuIsMeta = (menu & InputEvent.META_DOWN_MASK) != 0;
        if ((m & menu) != 0)
            sb.append(sidePrefix(s, menuIsMeta ? ModifierSides.META_LEFT : ModifierSides.CTRL_LEFT,
                    menuIsMeta ? ModifierSides.META_RIGHT : ModifierSides.CTRL_RIGHT)).append("menu ");
        if ((m & InputEvent.CTRL_DOWN_MASK) != 0 && (menu & InputEvent.CTRL_DOWN_MASK) == 0)
            sb.append(sidePrefix(s, ModifierSides.CTRL_LEFT, ModifierSides.CTRL_RIGHT)).append("ctrl ");
        if ((m & InputEvent.META_DOWN_MASK) != 0 && (menu & InputEvent.META_DOWN_MASK) == 0)
            sb.append(sidePrefix(s, ModifierSides.META_LEFT, ModifierSides.META_RIGHT)).append("meta ");
        if ((m & InputEvent.ALT_DOWN_MASK) != 0)
            sb.append(sidePrefix(s, ModifierSides.ALT_LEFT, ModifierSides.ALT_RIGHT)).append("alt ");
        if ((m & InputEvent.SHIFT_DOWN_MASK) != 0)
            sb.append(sidePrefix(s, ModifierSides.SHIFT_LEFT, ModifierSides.SHIFT_RIGHT)).append("shift ");
        return sb.append(keyName(kb.keyCode())).toString();
    }

    private static String sidePrefix(int sides, int leftBit, int rightBit) {
        boolean l = (sides & leftBit) != 0;
        boolean r = (sides & rightBit) != 0;
        if (l == r)
            return "";
        return l ? "l" : "r";
    }

    /** The inverse of {@link #encode(KeyStroke)}; null when the text is not a keystroke. */
    @Nullable
    public static KeyStroke decode(String text) {
        KeyBinding kb = decodeBinding(text);
        return kb == null ? null : kb.keyStroke();
    }

    /** The inverse of {@link #encode(KeyBinding)}; accepts both unsided and sided modifier tokens. */
    @Nullable
    public static KeyBinding decodeBinding(String text) {
        String s = text.strip();
        if (s.isEmpty())
            return null;
        String[] parts = s.split("\\s+");
        int menu = DesktopIntegration.menuShortcutMask;
        boolean menuIsMeta = (menu & InputEvent.META_DOWN_MASK) != 0;
        int mods = 0;
        int sides = 0;
        StringBuilder unsided = new StringBuilder();
        for (int i = 0; i < parts.length - 1; i++) {
            String tok = parts[i];
            switch (tok) {
                case "menu" -> { mods |= menu; unsided.append(menuIsMeta ? "meta " : "ctrl "); }
                case "lmenu" -> { mods |= menu; sides |= menuIsMeta ? ModifierSides.META_LEFT : ModifierSides.CTRL_LEFT; unsided.append(menuIsMeta ? "meta " : "ctrl "); }
                case "rmenu" -> { mods |= menu; sides |= menuIsMeta ? ModifierSides.META_RIGHT : ModifierSides.CTRL_RIGHT; unsided.append(menuIsMeta ? "meta " : "ctrl "); }
                case "ctrl", "control" -> { mods |= InputEvent.CTRL_DOWN_MASK; unsided.append("ctrl "); }
                case "lctrl" -> { mods |= InputEvent.CTRL_DOWN_MASK; sides |= ModifierSides.CTRL_LEFT; unsided.append("ctrl "); }
                case "rctrl" -> { mods |= InputEvent.CTRL_DOWN_MASK; sides |= ModifierSides.CTRL_RIGHT; unsided.append("ctrl "); }
                case "meta", "cmd" -> { mods |= InputEvent.META_DOWN_MASK; unsided.append("meta "); }
                case "lmeta", "lcmd" -> { mods |= InputEvent.META_DOWN_MASK; sides |= ModifierSides.META_LEFT; unsided.append("meta "); }
                case "rmeta", "rcmd" -> { mods |= InputEvent.META_DOWN_MASK; sides |= ModifierSides.META_RIGHT; unsided.append("meta "); }
                case "alt", "option" -> { mods |= InputEvent.ALT_DOWN_MASK; unsided.append("alt "); }
                case "lalt", "loption" -> { mods |= InputEvent.ALT_DOWN_MASK; sides |= ModifierSides.ALT_LEFT; unsided.append("alt "); }
                case "ralt", "roption" -> { mods |= InputEvent.ALT_DOWN_MASK; sides |= ModifierSides.ALT_RIGHT; unsided.append("alt "); }
                case "shift" -> { mods |= InputEvent.SHIFT_DOWN_MASK; unsided.append("shift "); }
                case "lshift" -> { mods |= InputEvent.SHIFT_DOWN_MASK; sides |= ModifierSides.SHIFT_LEFT; unsided.append("shift "); }
                case "rshift" -> { mods |= InputEvent.SHIFT_DOWN_MASK; sides |= ModifierSides.SHIFT_RIGHT; unsided.append("shift "); }
                default -> { return null; }
            }
        }
        String keyTok = parts[parts.length - 1];
        KeyStroke ks = KeyStroke.getKeyStroke(unsided.append(keyTok).toString());
        if (ks == null || ks.isOnKeyRelease() || ks.getKeyCode() == KeyEvent.VK_UNDEFINED)
            return null;
        return new KeyBinding(KeyStroke.getKeyStroke(ks.getKeyCode(), mods), sides);
    }

    /** The name KeyStroke.getKeyStroke(String) reads back: the VK_ constant without its prefix. */
    public static String keyName(int code) {
        for (java.lang.reflect.Field f : KeyEvent.class.getFields()) {
            if (!f.getName().startsWith("VK_") || f.getType() != int.class)
                continue;
            try {
                if (f.getInt(null) == code)
                    return f.getName().substring(3);
            } catch (IllegalAccessException ignored) {
                // public static fields: not reachable
            }
        }
        return Integer.toString(code);
    }

    /** The VK_ code of a name from {@link #keyName}; VK_UNDEFINED when there is none. */
    public static int keyCode(String name) {
        try {
            return KeyEvent.class.getField("VK_" + name).getInt(null);
        } catch (ReflectiveOperationException e) {
            return KeyEvent.VK_UNDEFINED;
        }
    }

    private KeyBindings() {}
}
