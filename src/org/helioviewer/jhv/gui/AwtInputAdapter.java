package org.helioviewer.jhv.gui;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.FocusEvent;
import java.awt.event.FocusListener;
import java.awt.event.KeyEvent;
import java.awt.event.KeyListener;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.event.WindowEvent;
import java.awt.event.WindowFocusListener;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.annotation.Nullable;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JTable;
import javax.swing.JTree;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;

import org.helioviewer.jhv.display.Display;
import org.helioviewer.jhv.gui.component.CommandKeys;
import org.helioviewer.jhv.input.InputController;
import org.helioviewer.jhv.input.KeyInputEvent;
import org.helioviewer.jhv.input.PointerEvent;
import org.helioviewer.jhv.input.ScrollEvent;

public final class AwtInputAdapter extends MouseAdapter implements KeyListener, FocusListener {

    private static final AtomicBoolean WINDOW_KEYS_INSTALLED = new AtomicBoolean();
    private static final Set<Integer> CONSUMED_WINDOW_KEYS = new HashSet<>();
    private static final Component[] CANVAS_REF = {null};

    private static PointerEvent synthesizePointer(MouseEvent e) {
        return new PointerEvent(
                (int) (e.getX() * Display.pixelScale[0] + .5),
                (int) (e.getY() * Display.pixelScale[1] + .5),
                e.getButton(),
                e.getClickCount(),
                e.isShiftDown(),
                e.isPopupTrigger(),
                e.isMetaDown(), e.isAltDown(), e.isControlDown());
    }

    public static Point toAwtPoint(PointerEvent e) {
        return new Point((int) (e.x() / Display.pixelScale[0] + .5), (int) (e.y() / Display.pixelScale[1] + .5));
    }

    private static KeyInputEvent synthesizeKey(KeyEvent e) {
        return new KeyInputEvent(switch (e.getKeyCode()) {
            case KeyEvent.VK_BACK_SPACE -> KeyInputEvent.Key.BACKSPACE;
            case KeyEvent.VK_DELETE -> KeyInputEvent.Key.DELETE;
            case KeyEvent.VK_SPACE -> KeyInputEvent.Key.SPACE;
            case KeyEvent.VK_LEFT -> KeyInputEvent.Key.LEFT;
            case KeyEvent.VK_RIGHT -> KeyInputEvent.Key.RIGHT;
            case KeyEvent.VK_N -> KeyInputEvent.Key.N;
            case KeyEvent.VK_P -> KeyInputEvent.Key.P;
            case KeyEvent.VK_X -> KeyInputEvent.Key.X;
            case KeyEvent.VK_Y -> KeyInputEvent.Key.Y;
            case KeyEvent.VK_Z -> KeyInputEvent.Key.Z;
            default -> KeyInputEvent.Key.OTHER;
        }, e.isShiftDown(), e.isMetaDown(), e.isAltDown(), e.isControlDown(), e.getKeyCode());
    }

    /**
     * Route canvas keybindings across the entire Studio main window whenever it has focus,
     * rather than requiring the mouse to hover over or click the OpenGL canvas first.
     */
    static void installWindowKeys(Window mainWindow, Component canvas) {
        CANVAS_REF[0] = canvas;
        if (!WINDOW_KEYS_INSTALLED.compareAndSet(false, true))
            return;
        // CommandKeys must run first so panel/layout shortcuts are never shadowed by canvas keys.
        CommandKeys.install();
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(e -> {
            Window w = e.getComponent() == null ? null : SwingUtilities.getWindowAncestor(e.getComponent());
            if (w == null && e.getComponent() instanceof Window own)
                w = own;
            if (w == null || w != mainWindow)
                return false;
            Component focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
            boolean menuOpen = MenuSelectionManager.defaultManager().getSelectedPath().length > 0;
            return dispatchWindowKey(e, focus != null ? focus : e.getComponent(), CANVAS_REF[0], menuOpen);
        });
        mainWindow.addWindowFocusListener(new WindowFocusListener() {
            @Override
            public void windowGainedFocus(WindowEvent e) {}

            @Override
            public void windowLostFocus(WindowEvent e) {
                CONSUMED_WINDOW_KEYS.clear();
                InputController.focusLost();
            }
        });
    }

    static boolean isTextInput(@Nullable Component c) {
        if (c == null)
            return false;
        return c instanceof JTextComponent || (c instanceof JComboBox<?> cb && cb.isEditable());
    }

    static boolean isNavigationWidget(@Nullable Component c) {
        if (c == null)
            return false;
        return c instanceof JTable || c instanceof JTree || c instanceof JComboBox<?> || c instanceof JList<?>;
    }

    private static boolean isPlaybackNavigationKey(KeyEvent e) {
        int code = e.getKeyCode();
        if (code == KeyEvent.VK_SPACE)
            return !e.isMetaDown() && !e.isControlDown() && !e.isAltDown();
        if (code == KeyEvent.VK_LEFT || code == KeyEvent.VK_RIGHT)
            return !e.isMetaDown() && !e.isControlDown() && !e.isAltDown() && !e.isShiftDown();
        return false;
    }

    /** Package-private for checks: returns true when the event is handled and consumed. */
    static boolean dispatchWindowKey(KeyEvent e, @Nullable Component focus, @Nullable Component canvas, boolean menuOpen) {
        if (e.isConsumed())
            return false;
        // Let the canvas's own KeyListener handle events already targeted at the canvas so nothing runs twice.
        if (canvas != null && e.getComponent() == canvas)
            return false;
        int id = e.getID();
        if (id == KeyEvent.KEY_RELEASED) {
            boolean wasConsumed = CONSUMED_WINDOW_KEYS.remove(e.getKeyCode());
            if (wasConsumed) {
                InputController.keyReleased(synthesizeKey(e));
                e.consume();
                return true;
            }
            if (!isTextInput(focus))
                InputController.keyReleased(synthesizeKey(e));
            return false;
        }
        if (id != KeyEvent.KEY_PRESSED)
            return false;
        if (menuOpen || isTextInput(focus))
            return false;
        if (isPlaybackNavigationKey(e) && isNavigationWidget(focus))
            return false;
        if (InputController.keyPressed(synthesizeKey(e))) {
            CONSUMED_WINDOW_KEYS.add(e.getKeyCode());
            e.consume();
            return true;
        }
        return false;
    }

    @Override
    public void mouseClicked(MouseEvent e) {
        InputController.mouseClicked(synthesizePointer(e));
    }

    @Override
    public void mouseExited(MouseEvent e) {
        InputController.mouseExited(synthesizePointer(e));
    }

    @Override
    public void mousePressed(MouseEvent e) {
        ((Component) e.getSource()).requestFocusInWindow();
        InputController.mousePressed(synthesizePointer(e));
    }

    @Override
    public void mouseReleased(MouseEvent e) {
        InputController.mouseReleased(synthesizePointer(e));
    }

    @Override
    public void mouseDragged(MouseEvent e) {
        InputController.mouseDragged(synthesizePointer(e));
    }

    @Override
    public void mouseMoved(MouseEvent e) {
        InputController.mouseMoved(synthesizePointer(e));
    }

    @Override
    public void mouseEntered(MouseEvent e) {
        // Keep the existing hover-focus convenience unless the user is actively typing in a text field.
        Component owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        if (!isTextInput(owner))
            ((Component) e.getSource()).requestFocusInWindow();
    }

    @Override
    public void mouseWheelMoved(MouseWheelEvent e) {
        InputController.mouseWheelMoved(new ScrollEvent(
                (int) (e.getX() * Display.pixelScale[0] + .5),
                (int) (e.getY() * Display.pixelScale[1] + .5),
                e.getPreciseWheelRotation()));
    }

    @Override
    public void keyPressed(KeyEvent e) {
        if (InputController.keyPressed(synthesizeKey(e)))
            e.consume(); // Alt+F and Alt+V are slow zoom here, not the File and View menus (Windows, Linux)
    }

    @Override
    public void keyTyped(KeyEvent e) {}

    @Override
    public void keyReleased(KeyEvent e) {
        InputController.keyReleased(synthesizeKey(e));
    }

    @Override
    public void focusGained(FocusEvent e) {}

    @Override
    public void focusLost(FocusEvent e) {
        Component opposite = e.getOppositeComponent();
        Window mainWindow = MainFrame.get();
        boolean stayedInMain = opposite != null && mainWindow != null
                && (opposite == mainWindow || SwingUtilities.isDescendingFrom(opposite, mainWindow))
                && !isTextInput(opposite);
        if (!stayedInMain)
            InputController.focusLost();
    }
}
