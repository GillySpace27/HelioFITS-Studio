package org.helioviewer.jhv.gui.component;

import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.annotation.Nullable;
import javax.swing.Action;
import javax.swing.KeyStroke;

import org.helioviewer.jhv.gui.ActionCatalog;
import org.helioviewer.jhv.gui.MainFrame;
import org.helioviewer.jhv.gui.registry.KeyBinding;
import org.helioviewer.jhv.gui.registry.KeyBindings;
import org.helioviewer.jhv.gui.registry.ModifierSides;
import org.helioviewer.jhv.gui.registry.SetValues;

/**
 * Hands the layout and sidebar-section keys to their commands straight from the keyboard, ahead of
 * the menu bar (Gilly, 2026-11-08: only some of the new keys got through).
 *
 * <p>On a Mac the menu bar is the system's, and its key matching is by the character a key makes,
 * not by the key: Cmd+Shift+= arrives as "+", Cmd+Shift+- as "_", Cmd+Shift+0 as ")", none of which
 * is the key the accelerator names, and Option+digit makes a symbol. Here the key is matched by its
 * code, with those shifted characters read as the keys they sit on. Pressing a key a command owns
 * runs that command and consumes the press, so the menu never sees it twice.
 *
 * <p>This cannot bring back a key the system takes before the application sees it (Ctrl+digit
 * switches desktops when Mission Control has that on); the Mac defaults avoid those instead.
 *
 * <p>Only the commands listed in {@link #ids()} are routed, with any whose menu item the interface mode
 * has left out of the menus or that never had one ({@link MenuModes#offScreen}: no menu would run its shortcut), and with the
 * person's "Set ... to" entries ({@link SetValues}), and only while the main window has the
 * focus, which is where the menu bar's own accelerators work.
 *
 * <p>Never a system key: Cmd+Tab, Cmd+Shift+Tab, Cmd+Q, Cmd+H, Cmd+M, Cmd+Space and Cmd+` are
 * passed over before anything is matched, whatever a command is bound to (Gilly, 2026-11-09: Cmd+Tab
 * seemed shadowed). A press reaching Studio is logged for Cmd+Tab, so the log says whether the system
 * handed it over.
 *
 * <p>The same press can reach a command twice on a Mac: once from here and once from the system menu
 * bar, whose accelerator the same Action carries, if the menu does not honour a consumed event. A toggle
 * pressed twice does nothing and Collapse All would count two presses, so each routed Action runs through
 * {@link #fresh}, which drops the second of two identical calls within {@link #DOUBLE_MS}.
 */
public final class CommandKeys {

    private static final AtomicBoolean INSTALLED = new AtomicBoolean();
    /** The key code of the press just run, so a held key does not repeat the command; -1 for none (guards.py ratchet: final holder). */
    private static final int[] HELD = {-1};
    /** Two calls of one command closer than this are one key press, delivered twice. Faster than anyone taps. */
    static final long DOUBLE_MS = 120;
    private static final String[] LAST_ID = {""};
    private static final long[] LAST_AT = {0};
    private static final int MODS = InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK | InputEvent.META_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK;

    private CommandKeys() {}

    /** The routed commands: the sidebar sections and the layout and scale keys. */
    static List<String> ids() {
        List<String> ids = new ArrayList<>(List.of("toggleLeftSidebar", "toggleRightSidebar", "toggleTimeline",
                "interfaceScaleUp", "interfaceScaleDown", "interfaceScaleReset"));
        for (boolean right : new boolean[]{false, true}) {
            ids.add(PanelKeys.idAll(right));
            for (int n = 1; n <= PanelKeys.SLOTS; n++)
                ids.add(PanelKeys.id(right, n));
        }
        return ids;
    }

    /**
     * Whether this call of command {@code id} is a real press: false when the same command ran less than
     * {@link #DOUBLE_MS} ago, which is the one press arriving by both routes.
     */
    public static boolean fresh(String id) {
        return fresh(id, System.nanoTime() / 1_000_000);
    }

    static synchronized boolean fresh(String id, long nowMs) {
        boolean twice = id.equals(LAST_ID[0]) && nowMs - LAST_AT[0] < DOUBLE_MS;
        LAST_ID[0] = id;
        LAST_AT[0] = nowMs;
        return !twice;
    }

    /** The keys the system owns on a Mac, which Studio never takes: app switching, quit, hide, minimize, Spotlight, window cycling. */
    static boolean isSystemKey(KeyEvent e) {
        if ((e.getModifiersEx() & InputEvent.META_DOWN_MASK) == 0)
            return false;
        return switch (e.getKeyCode()) {
            case KeyEvent.VK_TAB, KeyEvent.VK_Q, KeyEvent.VK_H, KeyEvent.VK_M, KeyEvent.VK_SPACE, KeyEvent.VK_BACK_QUOTE -> true;
            default -> false;
        };
    }

    /** Watch the keyboard for the whole application. Once. */
    public static void install() {
        if (INSTALLED.compareAndSet(false, true))
            KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(CommandKeys::onKey);
    }

    /** Package-private for the check: true consumes the event. */
    static boolean onKey(KeyEvent e) {
        ModifierSides.onKey(e);
        if (e.isConsumed())
            return false;
        if (e.getID() == KeyEvent.KEY_RELEASED) {
            HELD[0] = -1;
            return false;
        }
        if (e.getID() == KeyEvent.KEY_PRESSED && isSystemKey(e)) {
            if (e.getKeyCode() == KeyEvent.VK_TAB)
                org.helioviewer.jhv.app.Log.info("Cmd+Tab reached Studio (passed on untouched); the system did not take it");
            return false;
        }
        boolean functionKey = e.getKeyCode() >= KeyEvent.VK_F1 && e.getKeyCode() <= KeyEvent.VK_F12; // may be bound with no modifier
        if (e.getID() != KeyEvent.KEY_PRESSED || !functionKey && (e.getModifiersEx() & (InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK | InputEvent.META_DOWN_MASK)) == 0)
            return false;
        Window w = e.getComponent() == null ? null : javax.swing.SwingUtilities.getWindowAncestor(e.getComponent());
        if (w == null && e.getComponent() instanceof Window own)
            w = own;
        if (w == null || w != MainFrame.get())
            return false;
        Action action = commandFor(e);
        if (action == null)
            return false;
        e.consume();
        if (HELD[0] == e.getKeyCode())
            return true; // key repeat
        HELD[0] = e.getKeyCode();
        if (action.isEnabled())
            action.actionPerformed(new ActionEvent(e.getComponent(), ActionEvent.ACTION_PERFORMED, ""));
        return true;
    }

    /** The routed command whose keybinding this press matches (including any catalogued command with a sided binding), or null. */
    @Nullable
    static Action commandFor(KeyEvent e) {
        int code = keyOf(e);
        int heldSides = ModifierSides.activeSides(e);
        for (String id : ids()) {
            KeyBinding kb = KeyBindings.currentBinding(id);
            ActionCatalog.Entry entry = ActionCatalog.get(id);
            if (kb == null || entry == null)
                continue;
            if (kb.matches(e, code, heldSides))
                return entry.action();
        }
        for (ActionCatalog.Entry entry : ActionCatalog.all()) {
            KeyBinding kb = KeyBindings.fromAction(entry.action());
            if (kb != null && kb.matches(e, code, heldSides) && (kb.isSided() || MenuModes.offScreen(entry.id()) && !taken(e)))
                return entry.action();
        }
        for (SetValues.Entry set : SetValues.entries())
            if (KeyBindings.currentBinding(set.id()) instanceof KeyBinding kb && kb.matches(e, code, heldSides) && (kb.isSided() || !taken(e)))
                return new javax.swing.AbstractAction(set.title()) {
                    @Override
                    public void actionPerformed(ActionEvent a) {
                        set.run();
                    }
                };
        return null;
    }

    /** Whether the control with the keyboard, or one around it, answers this press itself: a menu bar is only asked after those. */
    private static boolean taken(KeyEvent e) {
        javax.swing.KeyStroke ks = javax.swing.KeyStroke.getKeyStrokeForEvent(e);
        int when = javax.swing.JComponent.WHEN_FOCUSED;
        for (java.awt.Component c = e.getComponent(); c != null; c = c.getParent()) {
            if (c instanceof javax.swing.JComponent jc && jc.isEnabled() && jc.getInputMap(when).get(ks) instanceof Object key && jc.getActionMap().get(key) != null)
                return true;
            when = javax.swing.JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT;
        }
        return false;
    }

    /**
     * The key a press is on. A shifted symbol is read as the key it sits on, because the system names
     * the character, not the key: + as =, _ as -, ) as 0. Other keys are their own code.
     */
    static int keyOf(KeyEvent e) {
        int code = e.getKeyCode();
        switch (code) {
            case KeyEvent.VK_PLUS:
                return KeyEvent.VK_EQUALS;
            case KeyEvent.VK_UNDERSCORE:
                return KeyEvent.VK_MINUS;
            case KeyEvent.VK_RIGHT_PARENTHESIS:
                return KeyEvent.VK_0;
            case KeyEvent.VK_UNDEFINED:
                return switch (e.getKeyChar()) {
                    case '+', '=' -> KeyEvent.VK_EQUALS;
                    case '_', '-' -> KeyEvent.VK_MINUS;
                    case ')', '0' -> KeyEvent.VK_0;
                    default -> code;
                };
            default:
                return code;
        }
    }
}
