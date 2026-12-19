package org.helioviewer.jhv.gui;

import java.awt.Component;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JSlider;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JTree;

import org.helioviewer.jhv.gui.registry.KeyBinding;
import org.helioviewer.jhv.gui.registry.ModifierSides;

/**
 * Verifies:
 * 1. Window-wide canvas keybindings work when non-text controls (buttons, sliders, checkboxes) have
 *    focus, while yielding cleanly to text inputs, open menus, and navigation widgets for Space/arrows.
 * 2. ModifierSides accurately distinguishes Left vs Right Ctrl, Alt/Option, Shift, and Meta/Cmd
 *    from AWT KeyEvent locations, and enforces sided matching and clash rules.
 *
 * <p>Run: java -Djava.awt.headless=true -cp "bin:extra/test-classes:resources:lib/*" org.helioviewer.jhv.gui.WindowCanvasKeysAndSidesCheck
 */
public final class WindowCanvasKeysAndSidesCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) {
        // 1. Focus classification guards for window-wide canvas keys
        JTextField textField = new JTextField();
        JComboBox<String> editableCombo = new JComboBox<>(new String[]{"A", "B"});
        editableCombo.setEditable(true);
        JComboBox<String> plainCombo = new JComboBox<>(new String[]{"A", "B"});
        JButton button = new JButton("Test");
        JSlider slider = new JSlider();
        JCheckBox checkBox = new JCheckBox("Check");
        JTable table = new JTable();
        JTree tree = new JTree();
        JList<String> list = new JList<>();
        JPanel canvas = new JPanel();

        expect("JTextField and editable JComboBox are text inputs",
                AwtInputAdapter.isTextInput(textField) && AwtInputAdapter.isTextInput(editableCombo));
        expect("button, slider, checkbox, and non-editable combo are not text inputs",
                !AwtInputAdapter.isTextInput(button) && !AwtInputAdapter.isTextInput(slider)
                        && !AwtInputAdapter.isTextInput(checkBox) && !AwtInputAdapter.isTextInput(plainCombo));
        expect("table, tree, combo, list are navigation widgets; button/slider/checkbox are not",
                AwtInputAdapter.isNavigationWidget(table) && AwtInputAdapter.isNavigationWidget(tree)
                        && AwtInputAdapter.isNavigationWidget(plainCombo) && AwtInputAdapter.isNavigationWidget(list)
                        && !AwtInputAdapter.isNavigationWidget(button) && !AwtInputAdapter.isNavigationWidget(slider)
                        && !AwtInputAdapter.isNavigationWidget(checkBox));

        // Events on text inputs, open menus, or the canvas itself are passed through untouched by dispatchWindowKey
        KeyEvent wOnText = new KeyEvent(textField, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_W, 'w');
        expect("W in a text field is never consumed by window canvas keys",
                !AwtInputAdapter.dispatchWindowKey(wOnText, textField, canvas, false) && !wOnText.isConsumed());

        KeyEvent wWithMenu = new KeyEvent(button, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_W, 'w');
        expect("W while a menu/popup is open is not consumed",
                !AwtInputAdapter.dispatchWindowKey(wWithMenu, button, canvas, true) && !wWithMenu.isConsumed());

        KeyEvent wOnCanvas = new KeyEvent(canvas, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_W, 'w');
        expect("events already aimed at the canvas pass through to its own KeyListener",
                !AwtInputAdapter.dispatchWindowKey(wOnCanvas, canvas, canvas, false));

        KeyEvent spaceOnTable = new KeyEvent(table, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_SPACE, ' ');
        KeyEvent leftOnTree = new KeyEvent(tree, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_LEFT, KeyEvent.CHAR_UNDEFINED);
        KeyEvent rightOnCombo = new KeyEvent(plainCombo, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_RIGHT, KeyEvent.CHAR_UNDEFINED);
        expect("Space/Left/Right on table/tree/combo are left to the navigation widget",
                !AwtInputAdapter.dispatchWindowKey(spaceOnTable, table, canvas, false)
                        && !AwtInputAdapter.dispatchWindowKey(leftOnTree, tree, canvas, false)
                        && !AwtInputAdapter.dispatchWindowKey(rightOnCombo, plainCombo, canvas, false));

        // 2. ModifierSides: Left vs Right tracking for all 4 modifier families
        Component src = new JPanel();
        int[][] families = {
                {KeyEvent.VK_CONTROL, InputEvent.CTRL_DOWN_MASK, ModifierSides.CTRL_LEFT, ModifierSides.CTRL_RIGHT},
                {KeyEvent.VK_ALT, InputEvent.ALT_DOWN_MASK, ModifierSides.ALT_LEFT, ModifierSides.ALT_RIGHT},
                {KeyEvent.VK_SHIFT, InputEvent.SHIFT_DOWN_MASK, ModifierSides.SHIFT_LEFT, ModifierSides.SHIFT_RIGHT},
                {KeyEvent.VK_META, InputEvent.META_DOWN_MASK, ModifierSides.META_LEFT, ModifierSides.META_RIGHT},
        };
        for (int[] fam : families) {
            int vk = fam[0], modMask = fam[1], leftBit = fam[2], rightBit = fam[3];
            ModifierSides.clear();

            KeyBinding leftBind = KeyBinding.of(KeyEvent.VK_1, modMask, leftBit);
            KeyBinding rightBind = KeyBinding.of(KeyEvent.VK_1, modMask, rightBit);
            KeyBinding anyBind = KeyBinding.of(KeyEvent.VK_1, modMask, 0);

            // Press Left modifier, then press 1
            KeyEvent leftDown = new KeyEvent(src, KeyEvent.KEY_PRESSED, 0, modMask, vk, KeyEvent.CHAR_UNDEFINED, KeyEvent.KEY_LOCATION_LEFT);
            ModifierSides.onKey(leftDown);
            KeyEvent oneWithMod = new KeyEvent(src, KeyEvent.KEY_PRESSED, 0, modMask, KeyEvent.VK_1, '1');
            int held = ModifierSides.activeSides(oneWithMod);
            expect("VK " + vk + " left press matches left binding and any binding, not right",
                    held == leftBit && leftBind.matches(oneWithMod, KeyEvent.VK_1, held)
                            && anyBind.matches(oneWithMod, KeyEvent.VK_1, held)
                            && !rightBind.matches(oneWithMod, KeyEvent.VK_1, held));

            // Release Left modifier, press Right modifier, then press 1
            ModifierSides.onKey(new KeyEvent(src, KeyEvent.KEY_RELEASED, 0, 0, vk, KeyEvent.CHAR_UNDEFINED, KeyEvent.KEY_LOCATION_LEFT));
            ModifierSides.onKey(new KeyEvent(src, KeyEvent.KEY_PRESSED, 0, modMask, vk, KeyEvent.CHAR_UNDEFINED, KeyEvent.KEY_LOCATION_RIGHT));
            held = ModifierSides.activeSides(oneWithMod);
            expect("VK " + vk + " right press matches right binding and any binding, not left",
                    held == rightBit && rightBind.matches(oneWithMod, KeyEvent.VK_1, held)
                            && anyBind.matches(oneWithMod, KeyEvent.VK_1, held)
                            && !leftBind.matches(oneWithMod, KeyEvent.VK_1, held));

            expect("VK " + vk + " left and right bindings do not clash, unsided clashes with both",
                    !leftBind.clashesWith(rightBind) && anyBind.clashesWith(leftBind) && anyBind.clashesWith(rightBind));
        }
        ModifierSides.clear();

        System.out.println(failures == 0 ? "WindowCanvasKeysAndSidesCheck: PASS" : "WindowCanvasKeysAndSidesCheck: " + failures + " FAILURE(S)");
        if (failures != 0)
            System.exit(1);
    }

    private WindowCanvasKeysAndSidesCheck() {}
}
