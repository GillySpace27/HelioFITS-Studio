package org.helioviewer.jhv.gui.component;

import java.awt.BorderLayout;
import java.awt.Font;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;

import javax.annotation.Nullable;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.app.Theme;
import org.helioviewer.jhv.gui.ComponentUtils;
import org.helioviewer.jhv.gui.UIGlobals;

// This panel consists of a toggle button and one arbitrary component. Clicking
// the toggle button will toggle the visibility of the component.
@SuppressWarnings({"serial", "this-escape"})
public class CollapsiblePane extends JComponent implements ActionListener {

    // A section title is a heading, not one more line of the body text underneath it, so it is
    // stepped up from the UI font instead of down from it. The step is added to whatever size the
    // UI font currently has rather than written as a point size, so a larger system font or a
    // different look-and-feel carries the headers up with it.
    private static final int CHILD_INDENT = 12; // how far a nested section steps in from its parent

    final CollapsiblePaneButton toggleButton;

    /** Carries the band's fill behind whatever sits beside the title, so there is no notch in it. */
    private final JPanel header = new JPanel(new BorderLayout()) {
        // The title's band stops a row short and draws the groove in that last row (see
        // CollapsiblePaneButton). The strip beside it is not part of that button, so without this
        // the groove broke off under the padlock and the strip looked taller than the band.
        @Override
        protected void paintComponent(java.awt.Graphics g) {
            super.paintComponent(g);
            g.setColor(Theme.current().get(Theme.Token.Background));
            g.fillRect(0, getHeight() - 1, getWidth(), 1);
        }
    };
    @Nullable
    private JComponent accessory;
    @Nullable
    private JPanel accessorySlot;
    private final JComponent managed;
    private final float headerSize;
    private String title;
    @Nullable
    private Icon sectionIcon;

    public CollapsiblePane(String _title, JComponent _managed, boolean startExpanded) {
        this(_title, _managed, startExpanded, false);
    }

    // child=true renders a subordinate (nested) section: regular weight instead of bold,
    // so it reads as a child of the bold parent header it sits indented beneath.
    public CollapsiblePane(String _title, JComponent _managed, boolean startExpanded, boolean child) {
        this(_title, _managed, startExpanded, child, null);
    }

    /** @param _sectionIcon a glyph for what the section holds, drawn between chevron and title; may be null */
    public CollapsiblePane(String _title, JComponent _managed, boolean startExpanded, boolean child, @Nullable Icon _sectionIcon) {
        this(_title, _managed, startExpanded, child, _sectionIcon, null);
    }

    /**
     * @param _prefKey what to remember this section's expansion under, when its title is not
     *                 unique across the window. Two sidebars can both hold a section called
     *                 Camera, and sharing one setting made each collapse the other.
     */
    public CollapsiblePane(String _title, JComponent _managed, boolean startExpanded, boolean child,
                           @Nullable Icon _sectionIcon, @Nullable String _prefKey) {
        prefKey = _prefKey;
        topLevel = !child;
        setLayout(new BorderLayout());

        managed = _managed;
        title = _title;
        // A section opens the way it was last left. Every launch used to open with every section
        // collapsed, so Layer options had to be clicked open every single time.
        boolean expanded = remembered(startExpanded);
        ComponentUtils.setVisible(managed, expanded);

        toggleButton = new CollapsiblePaneButton(child);
        header.setOpaque(true);
        UIGlobals.themed(header, c -> c.setBackground(PanelVisibility.headerFill(Theme.current(), child)));
        toggleButton.setSelected(expanded);
        // UIGlobals fills its fonts from the look and feel, which a headless check (and any code
        // that builds a section before the LAF is installed) never runs; fall back to the button's
        // own font rather than dying on a null. The look is unchanged wherever the app itself is
        // concerned, since by then uiFont is set.
        // At the heading level of View > Display Scaling, and tagged so a size change finds it.
        Font headerFont = UIGlobals.uiFont != null ? UIGlobals.headingFont(child)
                : toggleButton.getFont().deriveFont(child ? Font.PLAIN : Font.BOLD,
                toggleButton.getFont().getSize2D() + (child ? UIGlobals.CHILD_HEADING_STEP : UIGlobals.PARENT_HEADING_STEP));
        headerSize = headerFont.getSize2D();
        toggleButton.setFont(headerFont);
        toggleButton.putClientProperty(UIGlobals.HEADING, child);
        toggleButton.addActionListener(this);
        setSectionIcon(_sectionIcon); // sets the title too

        // Inset, so what reads as top level is exactly what runs the full width of the sidebar.
        // Weight and fill alone were not enough: a nested band is a different colour from the
        // parent band but the same shape in the same place, and shape is what the eye groups by.
        // The border is on the whole pane rather than the header, so the section's contents step
        // in with its title instead of hanging off the edge under an indented heading.
        if (!child) {
            // Where one panel ends and the next begins. Expanded, a section is a coloured band
            // followed by an undifferentiated stretch of contents, and the next band sits straight
            // on the end of it, so two open panels read as one long one with a stripe through the
            // middle. A rule and a few pixels of ground under each closes the block: the band
            // opens it, this ends it, and the gap says the next band belongs to something else.
            UIGlobals.themed(this, c -> restyle());
            // Section numbers follow what is on screen, so they are worked out again whenever
            // a sibling appears, goes, or moves. Only the displayed text changes, never getTitle().
            addHierarchyListener(e -> renumberSiblings());
            addComponentListener(new java.awt.event.ComponentAdapter() {
                @Override
                public void componentShown(java.awt.event.ComponentEvent e) {
                    renumberSiblings();
                }

                @Override
                public void componentHidden(java.awt.event.ComponentEvent e) {
                    renumberSiblings();
                }
            });
        }
        if (child) {
            setBorder(BorderFactory.createEmptyBorder(0, CHILD_INDENT, 0, 0));
            // And the ground under its contents is stepped down from the panel's, so the nested
            // block reads as recessed rather than as another band on the same surface. The band
            // itself cannot carry this: a section header has to clear 3:1 against the panel, and
            // in a dark theme the parent band is already within a tenth of that floor, so there is
            // no darker band available. A body has no such rule, only that its text stays legible
            // on it, which Theme.nestedSurface() is what enforces.
            setOpaque(true);
            UIGlobals.themed(this, c -> c.setBackground(Theme.nestedSurface()));
            UIGlobals.themed(managed, c -> {
                c.setOpaque(true);
                c.setBackground(Theme.nestedSurface());
            });
        }
        header.add(toggleButton, BorderLayout.CENTER);
        add(header, BorderLayout.PAGE_START);
        add(managed, BorderLayout.CENTER);
    }

    /**
     * Never shorter than it asks to be, and free in width.
     *
     * <p>GridBagLayout lays everything out at its minimum size as soon as the container is short of
     * its preferred size in EITHER dimension (arrangeGrid, JDK 25 GridBagLayout.java:2070). The
     * sidebars squeeze width on purpose (SqueezeView), so every section there was always being laid
     * out at its minimum height. That is what emptied the Track CME table to its header, what cut the
     * layer lists short, and what made the image layer readout jump: its preferred height is held at
     * a high-water mark, but its minimum is recomputed from whatever the current frame says. Pinning
     * the minimum here fixes it once, for every section in both sidebars, rather than per panel.
     */
    @Override
    public java.awt.Dimension getMinimumSize() {
        return new java.awt.Dimension(0, getPreferredSize().height);
    }

    /**
     * Controls that ride at the trailing end of the header, in line with the title.
     *
     * <p>These used to be a row of their own under the header, because a button placed here sits
     * outside the toggle that paints the header's coloured band and left a notch of window
     * background in it. The notch is the thing to fix, not the placement: the strip carries the
     * same fill, so the band is continuous and the controls are on it. A row of their own cost a
     * whole line of sidebar height per section and read as content rather than as chrome.
     */
    public void setAccessory(@Nullable JComponent accessory) {
        if (accessorySlot != null)
            header.remove(accessorySlot);
        accessorySlot = null;
        this.accessory = accessory;
        if (accessory != null) {
            accessory.setOpaque(false);
            // Inside the band and nowhere else: the title's button is a row shorter than the
            // header (its groove), so the strip leaves that row free, and is centred in the rest
            // at its own size (a FlowLayout inside would stick to the top of a taller band).
            JPanel slot = new JPanel(new java.awt.GridBagLayout());
            slot.setOpaque(false);
            slot.setBorder(BorderFactory.createEmptyBorder(0, 0, 1, 0));
            slot.add(accessory);
            accessorySlot = slot;
            header.add(slot, BorderLayout.LINE_END);
        }
        header.revalidate();
    }

    /** The section's own glyph, or null for none. The chevron keeps its place in front of it. */
    public void setSectionIcon(@Nullable Icon icon) {
        // Sized to this header's font, not left at whatever the constant was built for: the
        // Buttons toolbar glyphs are 18pt, which beside a title is a picture rather than a bullet.
        sectionIcon = icon instanceof GlyphIcon glyph ? glyph.derive(headerSize) : icon;
        setTitle(title);
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String _title) {
        title = _title;
        // Icon and title, not one string: concatenating them put the chevron's HTML in front of
        // the text and left the gap between them spelled as a non-breaking space.
        if (pinned) // no chevron: there is nothing to click, so nothing should invite a click
            toggleButton.setIcons(sectionIcon, null);
        else
            toggleButton.setIcons(toggleButton.isSelected() ? Buttons.chevronDown : Buttons.chevronRight, sectionIcon);
        toggleButton.setText(PanelVisibility.numberPrefix(number, side()) + title);
        // The side's modifier is held: its numbers stand out in a box (PanelKeyHint). Painted over the
        // same text, so the headers do not move.
        refreshBadge();
        toggleButton.setToolTipText(pinned ? title + ", for what is selected above" : (toggleButton.isSelected() ? "Hide" : "Show") + " the " + title + " controls");
    }

    /** Box the key number while this side's modifier is held (PanelKeyHint), or clear it. Repaints only. */
    void refreshBadge() {
        toggleButton.setBadge(number > 0 && PanelKeyHint.lit(side()) ? side() + "" + number : null);
    }

    private boolean pinned;

    /** Held open for good (pinOpen): no fold state of its own. */
    public boolean isPinned() {
        return pinned;
    }
    private final boolean topLevel;
    private int number; // 1-based place among the visible top-level sections beside it, 0 for none

    /** The border and title colour for the current theme and options; the theme-switch recipe of a top-level section. */
    private void restyle() {
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, PanelVisibility.separatorThickness(), 0, UIGlobals.separator()),
                BorderFactory.createEmptyBorder(0, 0, PanelVisibility.sectionGap(), 0)));
        header.setBackground(PanelVisibility.headerFill(Theme.current(), false));
        toggleButton.restyle();
        renumberSiblings();
        revalidate();
    }

    /** Number the visible top-level sections in the order they are laid out in their parent. */
    private void renumberSiblings() {
        java.awt.Container parent = getParent();
        if (parent == null) {
            setNumber(0);
            return;
        }
        int shown = 0;
        for (java.awt.Component c : parent.getComponents())
            if (c instanceof CollapsiblePane p && p.topLevel && p.isVisible())
                shown++;
        int n = 0;
        // A lone section is not one of a series, so it gets no number.
        for (java.awt.Component c : parent.getComponents())
            if (c instanceof CollapsiblePane p && p.topLevel)
                p.setNumber(p.isVisible() && shown > 1 ? ++n : 0);
    }

    /** L for a section in the left sidebar, R for the right one, so a number says which key reaches it. */
    private char side() {
        return getParent() != null && getParent() == RightSidebar.getInstance().pane() ? 'R' : 'L';
    }

    private void setNumber(int n) {
        number = n;
        if (!toggleButton.getText().equals(PanelVisibility.numberPrefix(n, side()) + title))
            setTitle(title);
    }

    /** The number shown in front of this section's title, or 0. For checks. */
    public int number() {
        return number;
    }

    /**
     * Hold this section open for good: no chevron, no click, no remembered fold state.
     *
     * <p>For a section whose whole job is to be the controls for what is selected above it. A
     * layer's options are not an aside to be tidied away; folding them left a layer selected with
     * no way to adjust it and nothing on screen saying why. If the options are in the way, the
     * section they belong to (Image Layers, Overlays) closes and takes them with it.
     */
    public void pinOpen() {
        pinned = true;
        setExpanded(true);
        toggleButton.removeActionListener(this);
        setTitle(title); // redraw without the chevron
    }

    public void setExpanded(boolean expanded) {
        if (pinned)
            expanded = true; // PresentationMode.openEverything only ever opens; nothing else may close this
        ComponentUtils.setVisible(managed, expanded);
        if (expanded)
            restoreNested(managed);
        toggleButton.setSelected(expanded);
        setTitle(title);
        if (expanded && onExpand != null)
            onExpand.run();
    }

    @Nullable
    private Runnable onExpand;

    /**
     * Run after this section opens, to hide again what its content had hidden on purpose.
     *
     * <p>Opening is a recursive setVisible (ComponentUtils.setVisible), so a row that hides itself
     * when it does not apply (a FITS-only row on a JPEG2000 layer, a plane picker for a one-image
     * file) comes back on every open. A section whose content decides its own rows passes the
     * code that decides them here.
     */
    public void setOnExpand(@Nullable Runnable r) {
        onExpand = r;
    }

    /**
     * Give nested sections their own fold state back.
     *
     * <p>ComponentUtils.setVisible above is recursive, which is what a section needs for content
     * that hides parts of itself, and is exactly wrong for content that is another section: opening
     * a parent opened every child inside it, whatever the child's chevron said. A layer's options
     * are three sections inside one, so this is the difference between the fold state meaning
     * something and it being reset on every layer you click.
     */
    private static void restoreNested(java.awt.Component c) {
        if (c instanceof CollapsiblePane pane) {
            ComponentUtils.setVisible(pane.managed, pane.isExpanded());
            if (pane.isExpanded())
                restoreNested(pane.managed);
        } else if (c instanceof java.awt.Container cont) {
            for (java.awt.Component child : cont.getComponents())
                restoreNested(child);
        }
    }

    /**
     * Blink the header a few times: "it is here".
     *
     * <p>For the panel lock. Locked, a palette's toolbar button cannot show or hide the panel, but
     * that is exactly when you most want to know WHERE it went, and unlocking, hunting, and
     * locking again to find out is a worse answer than the question deserves. So a locked button
     * reveals the section and blinks it instead of moving anything.
     *
     * <p>Three blinks at 180 ms, which is long enough to catch out of the corner of an eye and
     * short enough to be over before it becomes something happening AT you. The band's own colour
     * is put back at the end rather than assumed, because a theme switch may have changed it while
     * the timer was running.
     *
     * <p>One blink at a time: a section folded and opened again inside a second starts a new one, and
     * reading the colours to put back in the middle of the first would keep the highlight for good.
     */
    public void flash() {
        endFlash();
        // The whole band, which means the button too. The header panel's own background shows
        // only where nothing is drawn over it, and that is the strip the docking icons sit in:
        // the accessory is non-opaque, the toggle button paints its own fill across everything
        // else. Colouring the header alone therefore blinked the three icons and left the title
        // and its band sitting there unmoved, which reads as a glitch rather than as an answer.
        java.awt.Color wasHeader = header.getBackground();
        java.awt.Color wasButton = toggleButton.getBackground();
        boolean wasOpaque = toggleButton.isOpaque();
        java.awt.Color hit = UIGlobals.separator();
        javax.swing.Timer timer = new javax.swing.Timer(180, null);
        int[] left = {6}; // three on, three off
        timer.addActionListener(e -> {
            boolean on = left[0] % 2 == 0;
            header.setBackground(on ? hit : wasHeader);
            toggleButton.setOpaque(on || wasOpaque);
            toggleButton.setBackground(on ? hit : wasButton);
            header.repaint();
            if (--left[0] <= 0)
                endFlash();
        });
        endFlash = () -> {
            timer.stop();
            header.setBackground(wasHeader);
            toggleButton.setOpaque(wasOpaque);
            toggleButton.setBackground(wasButton);
            header.repaint();
        };
        timer.setRepeats(true);
        timer.start();
    }

    /** Stop a blink that is running and put the header's own colours back. */
    void endFlash() {
        Runnable end = endFlash;
        endFlash = null;
        if (end != null)
            end.run();
    }

    /** Ends the blink that is running, null when there is none. */
    @Nullable
    private Runnable endFlash;

    public boolean isExpanded() {
        return toggleButton.isSelected();
    }

    /**
     * Put every foldable section under root back the way a click last left it.
     *
     * <p>For panels built once per layer and cached: each holds its own copy of a section shared by
     * name (Intensity, Geometry), so folding Intensity on one layer left it open on every layer
     * built before the click. Called when a cached panel is shown again, this makes the fold a
     * preference of the section rather than of whichever layer happened to be selected.
     */
    public static void followRemembered(java.awt.Component root) {
        if (root instanceof CollapsiblePane pane) {
            if (!pane.pinned && pane.prefKey != null) {
                boolean want = pane.remembered(pane.isExpanded());
                if (want != pane.isExpanded())
                    pane.setExpanded(want);
            }
            followRemembered(pane.managed);
        } else if (root instanceof java.awt.Container cont) {
            for (java.awt.Component child : cont.getComponents())
                followRemembered(child);
        }
    }

    /** How this section was last left by a click, or the fallback when it never was. */
    public boolean remembered(boolean fallback) {
        String stored = Settings.getProperty(key()); // pref: ui.section.
        return stored == null ? fallback : Boolean.parseBoolean(stored);
    }

    @Nullable
    private final String prefKey;

    private String key() {
        return "ui.section." + (prefKey != null ? prefKey : title).replace(' ', '_');
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        if (pinned)
            return;
        boolean expanded = !managed.isVisible();
        setExpanded(expanded);
        // pref: ui.section.
        Settings.setProperty(key(), Boolean.toString(expanded)); // a click is a preference; setExpanded from code is not
        Palette.syncToggles(); // a palette's toolbar button shows this fold state and was not told
        // A palette is packed to its contents and nothing in Swing repacks a window by itself, so
        // a section expanded inside one was simply cut off at the window edge. Only a pane living
        // in a dialog asks: the sidebar's panes are in the main frame's JScrollPane, which takes
        // up the change itself, and a section click must never resize the application window.
        // Palette.repackAll rather than pack() on the ancestor because it also re-docks, and a
        // docked palette is aligned to the top-right corner: growing it without re-docking walks
        // it off that corner. It ignores dialogs that are not palettes, and is a no-op when the
        // window already fits.
        if (SwingUtilities.getWindowAncestor(this) instanceof JDialog)
            Palette.repackAll();
    }

}
