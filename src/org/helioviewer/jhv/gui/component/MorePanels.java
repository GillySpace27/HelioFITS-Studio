package org.helioviewer.jhv.gui.component;

import java.awt.BorderLayout;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.SwingConstants;

import org.helioviewer.jhv.display.Compare;
import org.helioviewer.jhv.display.HdrGain;
import org.helioviewer.jhv.display.Pizza;
import org.helioviewer.jhv.gui.InterfaceMode;
import org.helioviewer.jhv.identify.IdentifySettings;
import org.helioviewer.jhv.layers.Layer;
import org.helioviewer.jhv.layers.Layers;

/**
 * The sidebar sections Simplified tucks away, and the "+ N more panels" row at the foot of each
 * sidebar that lists them.
 *
 * <p>A section is hidden where it stands: its place, its fold and the sidebar it lives in are the
 * person's and are not touched. Ticking one in the list keeps it on screen in Simplified from then
 * on. Anything that asks for a section by name (its toolbar button, a layer's settings button, a
 * tour) brings it out until the next launch.
 *
 * <p>A palette in a window of its own is left alone: somebody opened it.
 */
public final class MorePanels {

    private static final List<Footer> footers = new ArrayList<>(); // one per sidebar, for the life of the app
    /** Sections that are doing something to the picture now, and so stay on screen. */
    private static final Map<String, BooleanSupplier> IN_USE = Map.of(
            "3D Scene", () -> Layers.getLayers().stream().anyMatch(l -> l.kind() == Layer.Kind.SCENE),
            "HDR", () -> HdrGain.canvasEnabled(),
            "Compare", () -> Compare.getMode() != Compare.Mode.Off,
            "Pizza", Pizza::isOn,
            "Identify", IdentifySettings::highlightAll);
    private static final Map<String, Boolean> used = new ConcurrentHashMap<>(); // sticky until the next switch, as in MoreSettings

    private static String id(String title) {
        return "panel:" + title;
    }

    static boolean isAdvanced(String title) {
        return InterfaceMode.tucksPanel(title);
    }

    /** Whether the command {@code id} opens a section: for the Hide box. One that is not in a sidebar yet counts. */
    static boolean holds(String id) {
        return footers.stream().flatMap(f -> java.util.Arrays.stream(f.pane.getComponents())).anyMatch(c -> c instanceof CollapsiblePane p && id.equals(InterfaceMode.commandOfPanel(p.getTitle())))
                || InterfaceMode.panels().stream().anyMatch(t -> id.equals(InterfaceMode.commandOfPanel(t)));
    }

    /** Whether the section {@code title} is on screen in the current mode. */
    static boolean shows(String title) {
        return !InterfaceMode.simplified() || !isAdvanced(title) || InterfaceMode.isOpen(id(title)) || inUse(title);
    }

    private static boolean inUse(String title) {
        BooleanSupplier s = IN_USE.get(title);
        if (used.containsKey(title))
            return true;
        if (s == null || !s.getAsBoolean())
            return false;
        used.put(title, true);
        return true;
    }

    /** Somebody asked for this section by name: put it on screen. True when it was tucked away. */
    static boolean bring(CollapsiblePane pane) {
        if (pane.isVisible() || !isAdvanced(pane.getTitle()))
            return false;
        InterfaceMode.bring(id(pane.getTitle())); // the listeners show it
        return true;
    }

    /** The row for the foot of the sidebar whose sections are in {@code pane}. */
    public static JPanel footer(SideContentPane pane) {
        Footer f = new Footer(pane);
        footers.add(f);
        f.apply();
        return f;
    }

    private static final String AWAY = "hfs.away"; // on a section this has hidden

    /** The mode was switched: a section that is not in use any more may go. */
    static void startOver() {
        used.clear();
    }

    static void apply() {
        footers.forEach(Footer::apply);
        Palette.syncToggles();
    }

    @SuppressWarnings("serial")
    static final class Footer extends JPanel {

        private final SideContentPane pane;
        private final JButton row = Buttons.flat("");

        Footer(SideContentPane _pane) {
            super(new BorderLayout());
            pane = _pane;
            setOpaque(false);
            row.setHorizontalAlignment(SwingConstants.LEADING);
            row.setToolTipText("The panels the Simplified interface tucks away. Tick one to keep it in the sidebar.");
            row.addActionListener(e -> { // api: none: lists panels whose own commands show them
                JPopupMenu menu = menu();
                menu.show(row, 0, -menu.getPreferredSize().height);
            });
            add(row, BorderLayout.CENTER);
            // Sections come and go: plugins add theirs late, and the right bar rebuilds its stack.
            pane.addContainerListener(new java.awt.event.ContainerListener() {
                @Override
                public void componentAdded(java.awt.event.ContainerEvent e) {
                    apply();
                }

                @Override
                public void componentRemoved(java.awt.event.ContainerEvent e) {
                    apply();
                }
            });
        }

        private List<CollapsiblePane> advanced() {
            List<CollapsiblePane> out = new ArrayList<>();
            for (Component c : pane.getComponents())
                if (c instanceof CollapsiblePane p && isAdvanced(p.getTitle()))
                    out.add(p);
            return out;
        }

        JPopupMenu menu() {
            JPopupMenu menu = new JPopupMenu();
            for (CollapsiblePane p : advanced()) {
                String title = p.getTitle();
                JCheckBoxMenuItem item = new JCheckBoxMenuItem(title, p.isVisible());
                item.addActionListener(e -> { // api: none: the panel's own show command reaches it
                    used.remove(title);
                    InterfaceMode.keep(id(title), item.isSelected());
                    if (item.isSelected()) {
                        pane.reveal(p);
                        unfold(p);
                    }
                });
                menu.add(item);
            }
            return menu;
        }

        /**
         * Open the folds inside a section somebody has just fetched: two clicks went into fetching it, so
         * what is in it has to be the third. Only for now; the person's own folds are not stored over.
         */
        private static void unfold(java.awt.Container section) {
            for (Component c : section.getComponents()) {
                if (c instanceof CollapsiblePane nested)
                    nested.setExpanded(true);
                if (c instanceof java.awt.Container inner)
                    unfold(inner);
            }
        }

        /** Show and hide the sections for the current mode, and say how many are tucked away. */
        void apply() {
            int hidden = 0;
            List<CollapsiblePane> panes = advanced();
            for (CollapsiblePane p : panes) {
                boolean show = shows(p.getTitle());
                if (!show)
                    hidden++;
                if (p.isVisible() != show)
                    p.setVisible(show);
                p.putClientProperty(AWAY, show ? null : true);
            }
            for (Component c : pane.getComponents())
                if (c instanceof CollapsiblePane p && p.getClientProperty(AWAY) != null && !panes.contains(p)) { // the person brought it back
                    p.putClientProperty(AWAY, null);
                    p.setVisible(true);
                }
            row.setText(hidden == 0 ? "More panels" : "+ " + hidden + " more panel" + (hidden == 1 ? "" : "s"));
            boolean wanted = InterfaceMode.simplified() && !InterfaceMode.quiet() && !panes.isEmpty();
            if (isVisible() != wanted)
                setVisible(wanted);
        }
    }

    private MorePanels() {}
}
