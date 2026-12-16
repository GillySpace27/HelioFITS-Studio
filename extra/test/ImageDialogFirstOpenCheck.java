package org.helioviewer.jhv.gui.dialog;

import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;

import com.jidesoft.dialog.ButtonPanel;
import com.jidesoft.dialog.StandardDialog;

/**
 * feedback#38: Change Dataset as the first thing opened ImageDialog with no tabs, and
 * tabs.setSelectedIndex(0) threw "Index: 0, Tab count: 0". JIDE's StandardDialog builds its
 * content on the first pack() or show(), so showDialog must call initialize() first.
 */
public final class ImageDialogFirstOpenCheck {

    private static int failed;

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failed++;
    }

    /** Same shape as ImageDialog: the tabs are filled by createContentPanel, run lazily by JIDE. */
    private static final class Probe extends StandardDialog {
        final JTabbedPane tabs = new JTabbedPane();

        Probe() {
            super((java.awt.Frame) null, "probe", false);
        }

        @Override
        public ButtonPanel createButtonPanel() {
            return new ButtonPanel();
        }

        @Override
        public JComponent createContentPanel() {
            tabs.addTab("a", new JPanel());
            return tabs;
        }

        @Override
        public JComponent createBannerPanel() {
            return null;
        }
    }

    public static void main(String[] args) throws Exception {
        Path src = Path.of("src/org/helioviewer/jhv/gui/dialog/ImageDialog.java");
        if (!Files.exists(src)) {
            System.out.println("SKIP: run from the repository root");
            return;
        }
        if (GraphicsEnvironment.isHeadless()) {
            // A JDialog cannot be built headless; the source-order assertion below still runs.
            System.out.println("  skip the JIDE lazy-content probe: needs a display");
        } else {
            Probe p = new Probe();
            check(p.tabs.getTabCount() == 0, "JIDE leaves the tabs empty until the first pack or show");
            p.initialize();
            check(p.tabs.getTabCount() == 1, "initialize() builds the content");
            p.initialize();
            check(p.tabs.getTabCount() == 1, "initialize() twice builds it once");
            p.dispose();
        }

        String code = Files.readString(src);
        int open = code.indexOf("public void showDialog(boolean changeMode)");
        int init = code.indexOf("initialize();", open);
        int select = code.indexOf("tabs.setSelectedIndex(", open);
        check(open > 0 && init > open && select > init, "showDialog calls initialize() before it selects a tab");
        if (failed > 0)
            System.exit(1);
    }
}
