package org.helioviewer.jhv.gui.registry;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.swing.Action;
import javax.swing.KeyStroke;

import org.helioviewer.jhv.app.Platform;
import org.helioviewer.jhv.display.interaction.CanvasKeys;
import org.helioviewer.jhv.gui.ActionCatalog;

/**
 * Every keyboard shortcut in force right now, as rows for the shortcuts overlay (Cmd+/). Read
 * from the live sources each time and never kept: the catalogued commands' accelerators (what
 * {@link KeyBindings} applies, so a rebinding shows at once) and the bare canvas keys
 * ({@link CanvasKeys}), then the keys that cannot be changed ({@link #FIXED}). A command with no
 * shortcut has no row.
 */
public final class ShortcutIndex {

    /** One row: the section it sits in, the action's name and its key caps, one string per cap. */
    public record Row(String group, String name, List<String> caps) {}

    private static final Map<Integer, String> KEY_CAPS = Map.ofEntries(
            Map.entry(KeyEvent.VK_OPEN_BRACKET, "["), Map.entry(KeyEvent.VK_CLOSE_BRACKET, "]"),
            Map.entry(KeyEvent.VK_BACK_SLASH, "\\"), Map.entry(KeyEvent.VK_SLASH, "/"),
            Map.entry(KeyEvent.VK_EQUALS, "="), Map.entry(KeyEvent.VK_MINUS, "-"),
            Map.entry(KeyEvent.VK_COMMA, ","), Map.entry(KeyEvent.VK_PERIOD, "."),
            Map.entry(KeyEvent.VK_SEMICOLON, ";"), Map.entry(KeyEvent.VK_QUOTE, "'"),
            Map.entry(KeyEvent.VK_BACK_QUOTE, "`"), Map.entry(KeyEvent.VK_LEFT, "←"),
            Map.entry(KeyEvent.VK_RIGHT, "→"), Map.entry(KeyEvent.VK_UP, "↑"),
            Map.entry(KeyEvent.VK_DOWN, "↓"), Map.entry(KeyEvent.VK_ESCAPE, "Esc"));

    /**
     * Keys handled by a control itself, not rebindable, listed so the overlay shows every key (Gilly,
     * 2026-11-11). Kept by hand: Interaction, InteractionAnnotate, Shuttle, TimeSlider, ChartDrawGraphPane,
     * PresentationMode and the dialogs are where each comes from.
     */
    public static final List<Row> FIXED = List.of(
            new Row("Fixed keys", "Play or Pause (canvas, time slider)", List.of("Space")),
            new Row("Fixed keys", "Step a Frame (canvas, time slider)", List.of("←", "→")),
            new Row("Fixed keys", "Shuttle Reverse, Stop, Forward (anywhere but a text field)", List.of("J", "K", "L")),
            new Row("Fixed keys", "Trim Start, Trim End (time slider, timeline)", List.of("I", "O")),
            new Row("Fixed keys", "Hold to Turn About One Axis (canvas)", List.of("X", "Y", "Z")),
            new Row("Fixed keys", "Next, Previous Annotation (canvas, with Shift)", List.of("N", "P")),
            new Row("Fixed keys", "Remove Annotation (canvas, with Shift)", List.of("Delete")),
            new Row("Fixed keys", "Close a Dialog, Leave Present", List.of("Esc")));

    /** The rows for this platform. */
    public static List<Row> build() {
        return build(Platform.isMacOS());
    }

    public static List<Row> build(boolean mac) {
        List<Row> out = new ArrayList<>();
        for (ActionCatalog.Entry e : ActionCatalog.all()) {
            KeyBinding kb = KeyBindings.fromAction(e.action());
            if (kb == null)
                continue;
            ControlRegistry.Entry reg = ControlRegistry.get(e.id());
            out.add(new Row(group(e.menuPath()), reg != null ? reg.title() : e.id(), caps(kb, mac)));
        }
        for (SetValues.Entry s : SetValues.entries())
            if (KeyBindings.currentBinding(s.id()) instanceof KeyBinding kb)
                out.add(new Row("Set to a Value", s.title(), caps(kb, mac)));
        for (CanvasKeys.Cmd c : CanvasKeys.ALL) {
            int code = CanvasKeys.key(c.id());
            if (code < 0)
                continue;
            List<String> caps = new ArrayList<>();
            if (c.withCmd())
                caps.add(mac ? "⌘" : "Ctrl");
            caps.add(keyCap(code));
            out.add(new Row("Canvas", c.title().replace(" (with Cmd)", ""), caps));
        }
        out.addAll(FIXED);
        out.add(new Row("Fixed keys", "Hold for Faster Camera Keys (canvas)", List.of("Shift")));
        out.add(new Row("Fixed keys", "Hold for Slower Camera Keys (canvas)", List.of(mac ? "Option" : "Alt")));
        return out;
    }

    /** The menu a command lives in names its section; a command with no menu goes under Other. */
    static String group(String menuPath) {
        int slash = menuPath.indexOf('/');
        return slash > 0 ? menuPath.substring(0, slash) : "Other";
    }

    /** Key caps in the platform's order and spelling: Ctrl Option Shift ⌘ on a Mac (the symbol only for Command, as Google Docs does), Ctrl Alt Shift Meta elsewhere. */
    public static List<String> caps(KeyStroke ks, boolean mac) {
        return caps(KeyBinding.unsided(ks), mac);
    }

    public static List<String> caps(KeyBinding kb, boolean mac) {
        int m = kb.modifiers();
        int s = kb.sides();
        List<String> caps = new ArrayList<>();
        addCap(caps, m, s, InputEvent.CTRL_DOWN_MASK, ModifierSides.CTRL_LEFT, ModifierSides.CTRL_RIGHT, "Ctrl");
        addCap(caps, m, s, InputEvent.ALT_DOWN_MASK, ModifierSides.ALT_LEFT, ModifierSides.ALT_RIGHT, mac ? "Option" : "Alt");
        addCap(caps, m, s, InputEvent.SHIFT_DOWN_MASK, ModifierSides.SHIFT_LEFT, ModifierSides.SHIFT_RIGHT, "Shift");
        addCap(caps, m, s, InputEvent.META_DOWN_MASK, ModifierSides.META_LEFT, ModifierSides.META_RIGHT, mac ? "⌘" : "Meta");
        caps.add(keyCap(kb.keyCode()));
        return caps;
    }

    private static void addCap(List<String> caps, int mods, int sides, int modBit, int leftBit, int rightBit, String name) {
        if ((mods & modBit) == 0)
            return;
        boolean l = (sides & leftBit) != 0;
        boolean r = (sides & rightBit) != 0;
        if (l && !r)
            caps.add("Left " + name);
        else if (r && !l)
            caps.add("Right " + name);
        else
            caps.add(name);
    }

    static String keyCap(int code) {
        String cap = KEY_CAPS.get(code);
        return cap != null ? cap : KeyEvent.getKeyText(code).toUpperCase(Locale.ROOT);
    }

    /**
     * The rows whose name, section or keys contain every word of {@code query} (case-insensitive;
     * Cmd and Command match the Mac symbol). An empty query keeps every row.
     */
    public static List<Row> filter(List<Row> rows, String query) {
        String[] words = query.strip().toLowerCase(Locale.ROOT).replace("command", "⌘").replace("cmd", "⌘").split("\\s+");
        List<Row> out = new ArrayList<>();
        for (Row r : rows) {
            String hay = (r.name() + " " + r.group() + " " + String.join(" ", r.caps())).toLowerCase(Locale.ROOT);
            boolean all = true;
            for (String w : words)
                all &= w.isEmpty() || hay.contains(w);
            if (all)
                out.add(r);
        }
        return out;
    }

    private ShortcutIndex() {}
}
