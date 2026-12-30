package org.helioviewer.jhv.event.info;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.DefaultTableModel;

import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.display.CMETracker;
import org.helioviewer.jhv.display.CmeFronts;
import org.helioviewer.jhv.event.EventCache;
import org.helioviewer.jhv.event.EventListener;
import org.helioviewer.jhv.event.RelatedEvents;
import org.helioviewer.jhv.event.SWEKCatalog;
import org.helioviewer.jhv.event.SWEKDownloader;
import org.helioviewer.jhv.event.SWEKSupplier;
import org.helioviewer.jhv.event.SolarEvent;
import org.helioviewer.jhv.gui.MainFrame;
import org.helioviewer.jhv.gui.component.Buttons;
import org.helioviewer.jhv.gui.component.MainContentPanel;
import org.helioviewer.jhv.gui.component.RightSidebar;
import org.helioviewer.jhv.gui.component.PassWheelScrollPane;
import org.helioviewer.jhv.gui.component.Palette;
import org.helioviewer.jhv.movie.FrontMeasure;
import org.helioviewer.jhv.movie.Player;
import org.helioviewer.jhv.time.TimeUtils;

/**
 * Browse the CACTus CME events in the current movie range and pick one to lock onto: double-click
 * (or a Track button) jumps the playhead to the event onset, switches to Helioradial and engages
 * CMETracker, so the front holds a fixed screen radius. Track (Pin) moves the view with the front
 * instead, in the view the user has (CMETracker.enter).
 *
 * <p>A palette rather than the dialog it was. Picking a CME is not a question with one answer you
 * submit and are done with: you try one, watch the corona rubber-band around the front, and want
 * the next one, or the other mode, or the same one again after nudging the view. A dialog made
 * every one of those a reopen. This is the same reason Annotation stopped being a menu, and the
 * same reason the projection controls were a palette to begin with.
 *
 * <p>Kept in event.info (core) so the menu action need not import the SWEK plugin; the SWEK
 * panel's Track button calls in from the plugin side.
 */
@SuppressWarnings("serial")
public final class CactusTrackPanel extends JPanel implements EventListener.Handle, EventListener.Highlight {

    private static final String[] COLUMNS = {"Onset (UTC)", "km/s", "Width°", "PA°", "Source"};

    private static CactusTrackPanel instance;
    private static Palette palette;

    /**
     * The palette, built on first call and docked where it lives (the right sidebar unless the user
     * moved it). The toolbar calls this while it is being built, which is what puts the panel on
     * screen at launch; before, it only existed once the menu or the SWEK row had opened it.
     */
    public static Palette palette() {
        if (instance == null)
            instance = new CactusTrackPanel();
        if (palette == null) {
            palette = new Palette("Track CME", () -> instance, () -> {
                instance.ensureCactusLoaded();
                instance.reload();
            });
            palette.setIcon(Buttons.trackCme);
            palette.restoreHome(RightSidebar.getInstance());
        }
        return palette;
    }

    /** Show the palette wherever it lives and refresh it from the current event cache. */
    public static void open() {
        palette();
        instance.ensureCactusLoaded(); // pull CACTus events for the movie range if not already active
        instance.reload();
        palette.open();
    }

    private final DefaultTableModel model;
    private final JTable table;
    private final JLabel status;
    private final JCheckBox measure;
    private static final String MEASURE_KEY = "cme.measureFront";
    private static final AtomicInteger RUN = new AtomicInteger(); // the newest tracking measurement; an older one gives up
    private final List<RelatedEvents> rows = new ArrayList<>(); // aligned with model rows
    private boolean syncingSelection; // guard against the table<->canvas highlight feedback loop

    private CactusTrackPanel() {
        super(new BorderLayout());

        model = new DefaultTableModel(COLUMNS, 0) {
            @Override
            public boolean isCellEditable(int r, int c) {
                return false;
            }

            @Override
            public Class<?> getColumnClass(int c) {
                return c == 0 || c == 4 ? String.class : Integer.class; // numeric cols sort numerically
            }
        };
        table = new JTable(model);
        table.setAutoCreateRowSorter(true);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getTableHeader().setReorderingAllowed(false);
        table.getColumnModel().getColumn(0).setPreferredWidth(170);
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2)
                    trackSelected(CMETracker.getMode()); // double-click reuses whichever mode was last used
            }
        });
        // Row selection -> canvas/timeline: highlight the picked wedge (skip while we are the ones
        // mirroring a canvas-driven highlight, so the two directions don't ping-pong).
        table.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !syncingSelection)
                EventCache.highlight(selected());
        });

        status = new JLabel(" ");
        status.setBorder(javax.swing.BorderFactory.createEmptyBorder(4, 6, 4, 6));

        // One button per way of holding the front, rather than a mode selector plus a Track button.
        JButton trackWarpButton = new JButton("Track (Warp)");
        trackWarpButton.setToolTipText("Jump to this CME's onset and animate the Box-Cox warp (λ) so the front holds a fixed screen radius: the corona rubber-bands around a stationary front");
        trackWarpButton.addActionListener(e -> trackSelected(CMETracker.Mode.WARP));
        JButton trackCropButton = new JButton("Track (Crop)");
        trackCropButton.setToolTipText("Jump to this CME's onset and animate the outer radial crop instead, holding λ: the field of view widens to follow the front, like a zoom-out");
        trackCropButton.addActionListener(e -> trackSelected(CMETracker.Mode.CROP));
        JButton trackPinButton = new JButton("Track (Pin)");
        trackPinButton.setToolTipText("Move the view with this CME's front instead, at a fixed zoom with no warp: frame it first and it stays there, or it is centred");
        trackPinButton.addActionListener(e -> trackSelected(CMETracker.Mode.PIN)); // api: cmeTrack.mode
        JButton detailsButton = new JButton("Details…");
        detailsButton.addActionListener(e -> detailsSelected());
        JButton cancelButton = new JButton("Cancel");
        cancelButton.setToolTipText("Stop tracking and put the warp (λ), the crop and a pinned view back as they were before it started");
        cancelButton.addActionListener(e -> CMETracker.cancel());
        cancelButton.setEnabled(CMETracker.isTracking());
        CMETracker.addChangeListener(() -> cancelButton.setEnabled(CMETracker.isTracking())); // the panel lives for the app
        measure = new JCheckBox("Measure the front", Boolean.parseBoolean(Settings.getProperty(MEASURE_KEY)));
        measure.setToolTipText("<html>Take the catalogue's onset, speed and angle as a first guess only: find the front in each coronagraph frame's FITS values<br>"
                + "and follow that instead. The timelines plot both: the catalogue's speed dotted, the measured heights as points.<br>"
                + "Off: carry the catalogue's speed on from its onset</html>");
        measure.addActionListener(e -> { // api: cmeTrack.measure
            Settings.setProperty(MEASURE_KEY, Boolean.toString(measure.isSelected()));
            if (measure.isSelected())
                measureTracked();
            else
                backToCatalogue();
        });
        // No Close button: the palette's own header closes it, and in a sidebar there is nothing
        // to close. A dialog needed one; a panel that lives somewhere does not.
        JPanel buttons = CometTrackPanel.buttonRow(detailsButton, trackWarpButton, trackCropButton, trackPinButton);
        // Beside the status rather than a fifth button below: those rows already fill a narrow sidebar.
        JPanel top = new JPanel(new BorderLayout());
        top.add(status, BorderLayout.CENTER);
        top.add(cancelButton, BorderLayout.LINE_END);

        add(top, BorderLayout.PAGE_START);
        add(new PassWheelScrollPane(table, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED), BorderLayout.CENTER);
        JPanel bottom = new JPanel(new BorderLayout());
        measure.setName("cmeMeasureFront");
        org.helioviewer.jhv.gui.component.MoreSettings.beta(measure::isSelected, measure);
        bottom.add(measure, BorderLayout.PAGE_START);
        bottom.add(buttons, BorderLayout.CENTER);
        add(bottom, BorderLayout.PAGE_END);
        // No fixed size: that was the dialog's, 540 x 360, and in a sidebar it hid every row past the
        // fourteenth behind a scrollbar. The height is the rows'; see fitRows.
        fitRows();

        // Listen only while on screen. This used to hang off setVisible, which a dialog gets told
        // about and a panel in a folded section does not; an ancestor listener sees both being
        // added to a window and the section around it being folded away.
        addAncestorListener(new javax.swing.event.AncestorListener() {
            @Override
            public void ancestorAdded(javax.swing.event.AncestorEvent e) {
                EventCache.registerHandler(CactusTrackPanel.this);
                EventCache.addHighlightListener(CactusTrackPanel.this);
                // Here as well as on show: docked at launch, the palette is shown while the toolbar is
                // built, before the SWEK plugin has loaded the catalog, so that request finds no CACTus
                // and quietly does nothing. The window going on screen comes after the plugins.
                ensureCactusLoaded();
                reload();
            }

            @Override
            public void ancestorRemoved(javax.swing.event.AncestorEvent e) {
                EventCache.unregisterHandler(CactusTrackPanel.this);
                EventCache.removeHighlightListener(CactusTrackPanel.this);
            }

            @Override
            public void ancestorMoved(javax.swing.event.AncestorEvent e) {}
        });
    }

    // Make the panel self-sufficient: if CACTus isn't an active supplier yet, activate it and
    // request the current movie range, rather than requiring the user to tick it in the SWEK tree
    // first. The download is async; cacheUpdated below refreshes the table when it arrives.
    // Static so the cmeList command (TrackCommands) asks the same way. False when there is no CACTus supplier.
    public static boolean ensureCactusLoaded() {
        SWEKSupplier cactus = SWEKCatalog.findCactus();
        if (cactus == null)
            return false;
        if (!SWEKDownloader.isSupplierActive(cactus))
            SWEKDownloader.setSupplierActive(cactus, true);
        SWEKDownloader.requestForInterval(Player.getStartTime(), Player.getEndTime());
        return true;
    }

    /** The CACTus events in the loaded movie range, earliest onset first: the table's rows. */
    public static List<RelatedEvents> cactusEvents() {
        return EventCache.getEvents(Player.getStartTime(), Player.getEndTime()).stream()
                .filter(re -> representative(re).isCactus())
                .sorted((a, b) -> Long.compare(representative(a).start, representative(b).start))
                .toList();
    }

    @Override
    public void cacheUpdated() {
        java.awt.EventQueue.invokeLater(this::reload);
    }

    // Canvas/timeline -> table: when the global highlight changes (e.g. a wedge was clicked on the
    // canvas), select the matching row. Guarded so mirroring the highlight doesn't re-fire it.
    @Override
    public void highlightChanged() {
        java.awt.EventQueue.invokeLater(() -> {
            RelatedEvents hl = EventCache.getHighlighted();
            int modelRow = hl == null ? -1 : rows.indexOf(hl);
            syncingSelection = true;
            try {
                if (modelRow < 0)
                    table.clearSelection();
                else {
                    int viewRow = table.convertRowIndexToView(modelRow);
                    table.setRowSelectionInterval(viewRow, viewRow);
                    table.scrollRectToVisible(table.getCellRect(viewRow, 0, true));
                }
            } finally {
                syncingSelection = false;
            }
        });
    }

    private void reload() {
        syncingSelection = true; // rebuilding the model churns the selection; don't treat that as a user pick
        model.setRowCount(0);
        rows.clear();

        cactusEvents().forEach(re -> {
                    SolarEvent evt = representative(re);
                    SolarEvent.CMEParameters cme = evt.getCMEParameters();
                    rows.add(re);
                    model.addRow(new Object[]{
                            TimeUtils.formatShort(evt.start),
                            (int) Math.round(cme.speedKmPerSecond()),
                            (int) Math.round(cme.angularWidthDegree()),
                            (int) Math.round(cme.principalAngleDegree()),
                            evt.getSupplier().displayName()});
                });
        syncingSelection = false;
        highlightChanged(); // restore the row selection to whatever wedge is currently highlighted

        status.setText(rows.isEmpty()
                ? "No CACTus events in the loaded range. Enable HEK > CME > CACTus and load a coronagraph movie."
                : rows.size() + (rows.size() == 1 ? " CACTus event. Double-click it to track." : " CACTus events. Double-click one to track."));
        fitRows();
    }

    /**
     * Ask for exactly the height of every row, so a sidebar shows the whole list.
     *
     * <p>A JTable asks its scroll pane for 450 x 400 whatever it holds, and a scroll pane's own minimum
     * is about one header tall. The sidebar lays sections out in a GridBag, which drops every child to
     * its minimum as soon as it cannot give them all their preferred size, so the first launch that
     * docked this palette showed "23 CACTus event(s)" over a header with no rows under it and nothing
     * to double-click. Same fault, same container, as the layer lists before it. A popped-out window
     * smaller than the list still scrolls: the scroll pane stays, it just no longer decides the height.
     */
    void fitRows() {
        int height = Math.max(table.getRowHeight(), table.getPreferredSize().height); // one row's room when empty
        table.setPreferredScrollableViewportSize(new Dimension(table.getPreferredSize().width, height));
        revalidate();
    }

    /** Height only, as LayersPanel: never less than every row, and width left for SqueezeView to squeeze. */
    @Override
    public Dimension getMinimumSize() {
        return new Dimension(0, getPreferredSize().height);
    }

    private RelatedEvents selected() {
        int viewRow = table.getSelectedRow();
        if (viewRow < 0)
            return null;
        return rows.get(table.convertRowIndexToModel(viewRow));
    }

    private void trackSelected(CMETracker.Mode mode) {
        RelatedEvents re = selected();
        if (re == null)
            return;
        if (!Player.isAvailable()) { // setTime would silently no-op; don't switch projection / engage against a stale time
            status.setText("Load a coronagraph movie first: there is no movie to jump to.");
            return;
        }
        engage(re, mode);
        measureIfAsked();
    }

    /** With the box ticked, measures the CME that tracking has just been started on. */
    static void measureIfAsked() {
        if (instance != null && instance.measure.isSelected())
            instance.measureTracked();
    }

    private void measureTracked() {
        CmeFronts.Guess guess = CMETracker.guess();
        if (guess == null) {
            status.setText("Track a CME to measure its front.");
            return;
        }
        MainContentPanel timelines = MainFrame.getMainContentPanel();
        if (timelines != null)
            timelines.revealPlugins(); // the heights are plotted in that pane, which starts folded
        int run = RUN.get() + 1; // the one measureAndFollow starts; a newer one, or none, has the status line after it
        status.setText("Measuring the front (minutes the first time, for a long movie). Following the catalogue until then.");
        measureAndFollow(guess.speedKmSec(), guess.onsetMilli(), CMETracker.positionAngleDeg(), FrontMeasure.HALF_WIDTH, FrontMeasure.SIGMA,
                r -> {
                    if (run == RUN.get())
                        status.setText(r.summary());
                },
                t -> {
                    if (run == RUN.get())
                        status.setText("Not measured, following the catalogue: " + t.getMessage());
                });
    }

    /** The box unticked: the tracked CME goes on at the catalogue's speed, and its measured circle and curve go. */
    private void backToCatalogue() {
        dropMeasurement();
        CmeFronts.remove(measured); // even once nothing is tracked
        CmeFronts.Guess guess = CMETracker.guess();
        if (guess == null)
            return;
        CMETracker.follow(t -> guess.height((long) t));
        status.setText("Following the catalogue's speed.");
    }

    private static String measured = ""; // the front measured last, which unticking the box removes

    /** Another tracking starts: a measurement under way for the last one gives up. */
    public static void dropMeasurement() {
        RUN.incrementAndGet();
    }

    /**
     * Measures the front from this first guess and, if it is found and that CME is still the one
     * tracked, follows the measured path instead of the guess. Starting another gives this one up.
     * The guess is a named front from the start, so its height is in the timelines at once.
     */
    public static void measureAndFollow(double speedKmSec, long onsetMilli, double positionAngleDeg, double halfWidthDeg, double sigma,
                                        Consumer<FrontMeasure.Result> done, Consumer<Throwable> failed) {
        int run = RUN.incrementAndGet();
        BooleanSupplier superseded = () -> run != RUN.get() || CMETracker.guess() == null; // null too once a comet is tracked
        String name = FrontMeasure.name(onsetMilli, positionAngleDeg);
        measured = name;
        CmeFronts.put(new CmeFronts.Front(name, positionAngleDeg, new CmeFronts.Guess(onsetMilli, speedKmSec)));
        FrontMeasure.start(name, CMETracker.constantSpeed(speedKmSec, onsetMilli), positionAngleDeg, halfWidthDeg, sigma,
                superseded, r -> {
                    if (!r.path().isEmpty() && !superseded.getAsBoolean()) {
                        CmeFronts.Front f = r.front("", positionAngleDeg);
                        CMETracker.follow(t -> f.height((long) t));
                    }
                    done.accept(r);
                }, failed);
    }

    /** Track a catalogued CME, as its Track button does. The caller checks Player.isAvailable(). */
    public static void engage(RelatedEvents re, CMETracker.Mode mode) {
        SolarEvent evt = representative(re);
        SolarEvent.CMEParameters cme = evt.getCMEParameters();
        engage(cme.speedKmPerSecond(), evt.start, cme.principalAngleDegree(), mode);
        EventCache.highlight(re);
    }

    /**
     * Track a front of constant speed from its onset on a fixed position angle: a catalogued CME's
     * parameters, or one's own for a CME the catalog missed. The caller checks Player.isAvailable().
     */
    public static void engage(double speedKmSec, long onsetMilli, double positionAngleDeg, CMETracker.Mode mode) {
        dropMeasurement();                            // it must not take this one's view
        CMETracker.stop();                            // disengage first: setTime fires listeners synchronously,
        CMETracker.setMode(mode);                     // ...and pick the knob before engaging
        CMETracker.enter(CMETracker.constantSpeed(speedKmSec, onsetMilli), onsetMilli); // so a still-registered tracker must not solve with stale params
        CMETracker.track(speedKmSec, onsetMilli, positionAngleDeg); // re-engage with this CME's params
    }

    private void detailsSelected() {
        RelatedEvents re = selected();
        if (re == null)
            return;
        new SWEKEventInformationDialog(re, representative(re)).setVisible(true);
    }

    // The time-earliest member, so its start matches the group's interval start (insertion order can
    // differ after events associate). Used for onset, sorting and the CME parameters.
    public static SolarEvent representative(RelatedEvents re) {
        return re.getClosestTo(re.getStart());
    }

}
