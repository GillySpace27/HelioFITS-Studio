package org.helioviewer.jhv.layers.selector;

import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DropMode;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.event.TableModelEvent;
import javax.swing.table.TableModel;

import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.gui.DesktopIntegration;
import org.helioviewer.jhv.gui.Interfaces;
import org.helioviewer.jhv.gui.TransferAccess;
import org.helioviewer.jhv.gui.UIGlobals;
import org.helioviewer.jhv.gui.UITimer;
import org.helioviewer.jhv.gui.component.MoviePanel;
import org.helioviewer.jhv.gui.component.PassWheelScrollPane;
import org.helioviewer.jhv.gui.component.TableValue;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layer;
import org.helioviewer.jhv.layers.Layers;

@SuppressWarnings("serial")
public final class LayersPanel extends JPanel {

    private static final int ICON_WIDTH = 12;

    static final int HANDLE_COL = 0; // the grip: the only place a row is picked up to reorder it
    static final int ENABLED_COL = 1;
    static final int MASTER_COL = 2;
    static final int NAME_COL = 3;
    static final int TIME_COL = 4;
    static final int FILTER_COL = 5;
    static final int DOWNLOAD_COL = 6;
    static final int REMOVE_COL = 7;
    // Deliberately a method, not a static final int. A constant would be inlined
    // into LayersTableModel at compile time, and an incremental build that
    // recompiled only this file would leave the model reporting a stale column
    // count (see the 6 >= 6 crash of 2026-09-10).
    static int numberColumns() { return REMOVE_COL + 1; }


    // Once the drag handle has been used, the height is the user's choice and auto-fit stops.
    // Before that the list grows to fit its layers, because opening at nine rows and being
    // resized by hand on every single use is the wrong default.

    private JScrollPane jsp; // sized to its contents, always: see showAllRows

    private final LayersTable grid;
    private boolean pressedOnHandle; // a drag counts only if it began on the grip
    private final LayerOptionSections sections;

    // Both tables show one selection between them, because there is one options section per table
    // and a row left highlighted in the other one reads as "this is also selected" while nothing
    // it offers is on screen. Selecting anywhere clears everywhere else.
    private static final List<LayersPanel> panels = new ArrayList<>();
    private static boolean crossClearing;

    private static class LayersTable extends JTable implements Interfaces.LazyComponent {

        LayersTable(TableModel tm) {
            super(tm);
            UITimer.register(this);
        }

        // Always the focused selection colours. FlatLaf swaps in its dimmed inactive pair when the table
        // loses focus, which is exactly when the selected layers' shared controls below are being worked,
        // so the rows those controls act on faded out while they were in use (Gilly, 2026-11-19). Read
        // from the defaults each time, so a theme switch still reaches them.
        @Override
        public java.awt.Color getSelectionBackground() {
            java.awt.Color c = javax.swing.UIManager.getColor("Table.selectionBackground");
            return c == null ? super.getSelectionBackground() : c;
        }

        @Override
        public java.awt.Color getSelectionForeground() {
            java.awt.Color c = javax.swing.UIManager.getColor("Table.selectionForeground");
            return c == null ? super.getSelectionForeground() : c;
        }

        @Override
        public void changeSelection(int row, int col, boolean toggle, boolean extend) {
            if (col != ENABLED_COL && col != MASTER_COL && col != REMOVE_COL)
                super.changeSelection(row, col, toggle, extend);
            // otherwise prevent changing selection
        }

        @Override
        public void tableChanged(TableModelEvent e) {
            if (e.getType() == TableModelEvent.UPDATE && e.getColumn() == TIME_COL) {
                dirtyTimeColumn = true;
                return;
            }

            super.tableChanged(e);
            if (e.getType() == TableModelEvent.INSERT) {
                int row = e.getLastRow();
                if (row >= 0 && getValueAt(row, 0) instanceof ImageLayer)
                    setRowSelectionInterval(row, row);
            }
        }

        // Repaint the whole table because ImageLayers can have heterogenous frame names.

        @Override
        public void repaint() {
            dirty = true;
        }

        @Override
        public void repaint(int x, int y, int width, int height) {
            if (dirtyRect == null)
                dirtyRect = new Rectangle(x, y, width, height);
            else
                dirtyRect.add(new Rectangle(x, y, width, height));
        }

        private boolean dirty = false;
        @Nullable
        private Rectangle dirtyRect;
        private boolean dirtyTimeColumn = false;

        @Override
        public void lazyRepaint() {
            if (dirty) {
                super.repaint();
            } else if (dirtyRect != null) {
                super.repaint(dirtyRect.x, dirtyRect.y, dirtyRect.width, dirtyRect.height);
            } else if (dirtyTimeColumn) {
                repaintTimeColumn();
            }
            dirty = false;
            dirtyRect = null;
            dirtyTimeColumn = false;
        }

        private void repaintTimeColumn() {
            Rectangle visible = getVisibleRect();
            Rectangle cell = getCellRect(0, TIME_COL, true);

            int x0 = Math.max(cell.x, visible.x);
            int x1 = Math.min(cell.x + cell.width, visible.x + visible.width);
            if (x0 < x1)
                super.repaint(x0, visible.y, x1 - x0, visible.height);
        }

    }

    // Frame-download progress (the "X / N" column) changed for some layer. Mark the table dirty so
    // its lazyRepaint flushes on the next UITimer tick — otherwise the count only refreshes on a
    // model/name update or mouse activity, and streaming JPX layers appeared frozen at "0 / N".
    public void downloadProgressChanged() {
        grid.repaint();
    }

    /** @param kind which of the three layer lists this table shows. */
    public LayersPanel(LayerOptionSections sections, Layer.Kind kind) {
        this.sections = sections;
        panels.add(this);
        setLayout(new GridBagLayout());
        LayersTableModel model = new LayersTableModel(kind);

        GridBagConstraints gc = new GridBagConstraints();
        gc.gridx = 0;
        gc.gridy = 0;
        gc.weightx = 1;
        gc.weighty = 1;
        gc.fill = GridBagConstraints.BOTH;

        grid = new LayersTable(model);

        // The list is sized to every row, so it never has anything of its own to scroll; a pane that handles the
        // wheel anyway keeps the events and the sidebar around it will not move while the pointer is over the list.
        jsp = new PassWheelScrollPane(grid, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        UIGlobals.themed(jsp, c -> c.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, UIGlobals.separator())));
        // Plain, so updateComponentTreeUI leaves it behind: the strip below the last row would
        // otherwise stay in the previous theme's colour after a switch.
        UIGlobals.themed(jsp.getViewport(), c -> c.setBackground(grid.getBackground()));
        add(jsp, gc);

        grid.setTableHeader(null);
        grid.setShowHorizontalLines(true);
        grid.setRowSelectionAllowed(true);
        // Multi-select: shift-click a run, cmd/ctrl-click to add one. changeSelection() below
        // already forwards the toggle/extend flags, so the gestures work as soon as the model
        // allows more than one row.
        grid.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        grid.setColumnSelectionAllowed(false);
        grid.setIntercellSpacing(new Dimension(0, 0));

        grid.getColumnModel().getColumn(HANDLE_COL).setCellRenderer(new CellRenderer.Handle());
        grid.getColumnModel().getColumn(HANDLE_COL).setPreferredWidth(ICON_WIDTH + 12); // room for the selected row's arrow
        grid.getColumnModel().getColumn(HANDLE_COL).setMaxWidth(ICON_WIDTH + 12);

        grid.getColumnModel().getColumn(ENABLED_COL).setCellRenderer(new CellRenderer.Enabled());
        grid.getColumnModel().getColumn(ENABLED_COL).setPreferredWidth(ICON_WIDTH + 8);
        grid.getColumnModel().getColumn(ENABLED_COL).setMaxWidth(ICON_WIDTH + 8);

        grid.getColumnModel().getColumn(MASTER_COL).setCellRenderer(new CellRenderer.Master());
        grid.getColumnModel().getColumn(MASTER_COL).setPreferredWidth(ICON_WIDTH + 8);
        grid.getColumnModel().getColumn(MASTER_COL).setMaxWidth(ICON_WIDTH + 8);

        grid.getColumnModel().getColumn(NAME_COL).setCellRenderer(new CellRenderer.Name());

        grid.getColumnModel().getColumn(TIME_COL).setCellRenderer(new CellRenderer.Time());
        int timeWidth = SwingUtilities.computeStringWidth(grid.getFontMetrics(CellRenderer.Time.font), "2000-01-01T12:00:00.000");
        grid.getColumnModel().getColumn(TIME_COL).setMinWidth(timeWidth);
        this.kind = kind;
        this.timeWidth = timeWidth;
        fitTimeColumn();

        grid.getColumnModel().getColumn(FILTER_COL).setCellRenderer(new CellRenderer.Filtered());
        grid.getColumnModel().getColumn(FILTER_COL).setPreferredWidth(ICON_WIDTH + 2);
        grid.getColumnModel().getColumn(FILTER_COL).setMaxWidth(ICON_WIDTH + 2);

        grid.getColumnModel().getColumn(DOWNLOAD_COL).setCellRenderer(new CellRenderer.Loading());
        grid.getColumnModel().getColumn(DOWNLOAD_COL).setPreferredWidth(ICON_WIDTH + 2);
        grid.getColumnModel().getColumn(DOWNLOAD_COL).setMaxWidth(ICON_WIDTH + 2);

        grid.getColumnModel().getColumn(REMOVE_COL).setCellRenderer(new CellRenderer.Remove());
        grid.getColumnModel().getColumn(REMOVE_COL).setPreferredWidth(ICON_WIDTH + 2);
        grid.getColumnModel().getColumn(REMOVE_COL).setMaxWidth(ICON_WIDTH + 2);

        grid.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting())
                refreshSelectedOptionsPanel();
        });

        model.addTableModelListener(e -> {
            fitTimeColumn();
            // Adding or removing a layer changes how tall the list wants to be, so refit unless
            // the user has taken the height over with the drag handle. A wholesale reload (session
            // restore) arrives as an UPDATE spanning every row rather than as inserts, and it
            // changes the count just as much: without it a restored five-layer list sat at the
            // nine-row opening floor with four rows of empty space under it.
            if (e.getType() != TableModelEvent.UPDATE || e.getLastRow() == Integer.MAX_VALUE)
                showAllRows();
            if (e.getType() != TableModelEvent.UPDATE || e.getColumn() == NAME_COL || e.getColumn() == TIME_COL)
                return;

            for (int row : grid.getSelectedRows())
                if (e.getFirstRow() <= row && row <= e.getLastRow()) {
                    refreshSelectedOptionsPanel();
                    break;
                }
        });

        grid.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                pressedOnHandle = grid.columnAtPoint(e.getPoint()) == HANDLE_COL;
                updateCursor(e, true); // the hand closes on the grab
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                updateCursor(e, false);
            }

            @Override
            public void mouseClicked(MouseEvent e) {
                TableValue v = TableValue.tableValueAtPoint(grid, e.getPoint());
                if (v == null || !(v.value instanceof Layer layer))
                    return;

                if ((v.col == NAME_COL || v.col == TIME_COL) && layer instanceof ImageLayer il && e.getClickCount() == 2) {
                    MoviePanel.getInstance().changeDataset(il);
                    return;
                }

                if (v.col == ENABLED_COL) {
                    layer.setEnabled(!layer.isEnabled());
                    model.updateCell(v.row, v.col);
                    Layers.fireLayerUpdated(layer); // the Grid palette mirrors this checkbox
                    DisplayController.render(1);
                } else if (v.col == MASTER_COL && layer instanceof ImageLayer il) {
                    Layers.setActiveImageLayer(il); // api: layerMaster
                    grid.repaint(); // the previous master's radio has to clear too
                } else if (v.col == MASTER_COL
                        && layer instanceof org.helioviewer.jhv.layers.TimelineSource ts && ts.canDriveTimeline()) {
                    Layers.setMasterTimelineSource(ts);
                    grid.repaint();
                } else if (v.col == REMOVE_COL && layer.isDeletable()) {
                    boolean selected = selectedLayer() == layer;
                    Layers.remove(layer);
                    if (selected)
                        selectExistingRow(v.row);
                }
            }
        });
        grid.addMouseMotionListener(new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                updateCursor(e, false);
            }
        });

        grid.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_C, DesktopIntegration.menuShortcutMask, false), "copy_time");
        grid.getActionMap().put("copy_time", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                Layer layer = selectedLayer();
                if (layer != null) {
                    String timeString = layer.getTimeString();
                    if (timeString != null)
                        TransferAccess.writeClipboard(timeString);
                }
            }
        });

        // Every list is draggable. Layers.render walks the registry in order, so a row's position
        // is its position in the draw order whichever kind it is, and an overlay dragged below
        // another is an overlay drawn on top of it.
        grid.setDragEnabled(true);
        grid.setDropMode(DropMode.INSERT_ROWS);
        grid.setTransferHandler(new TableRowTransferHandler(grid, () -> pressedOnHandle));

        showAllRows(); // and every time the row count changes, which is the only height it has
    }

    /**
     * Where a drag of dy pixels puts the list's height: between two rows and exactly all rows, so
     * the scrollbar vanishes once every layer fits.
     *
     * <p>The ceiling is held at or above the floor rather than taken as written, because with one
     * layer (or none) "all rows" is SHORTER than the two-row floor, and Math.clamp throws when the
     * bounds cross rather than picking one. A single-layer session therefore crashed on the first
     * pixel of any drag of the handle: IllegalArgumentException 41 &gt; 21.
     *
     * <p>Pure and package-private so LayerListResizeCheck can pin it: the arithmetic is the part
     * that breaks, and it needs no window to exercise.
     */
    public int getGridRowHeight() {
        return grid.getRowHeight();
    }

    @Nullable
    private Layer selectedLayer() {
        int row = grid.getSelectedRow();
        if (row < 0)
            return null;
        return grid.getValueAt(row, 0) instanceof Layer layer ? layer : null;
    }

    // Every selected row, in table order. getSelectedRow() alone returns the lowest-indexed one,
    // which under a multi-selection model silently reads as "the selection" while being one of it.
    private List<Layer> selectedLayers() {
        int[] rows = grid.getSelectedRows();
        List<Layer> picked = new ArrayList<>(rows.length);
        for (int row : rows)
            if (grid.getValueAt(row, 0) instanceof Layer layer)
                picked.add(layer);
        return picked;
    }

    // Open hand on the grip, closed while it is held or dragged; pointing hand over the checkbox, radio and x,
    // which react to a plain click; the ordinary arrow elsewhere. Only the grip starts a reorder.
    private void updateCursor(MouseEvent e, boolean pressed) {
        int row = grid.rowAtPoint(e.getPoint());
        boolean imageRow = row >= 0 && grid.getValueAt(row, 0) instanceof Layer;
        grid.setCursor(switch (LayerListCursor.kindAt(grid.columnAtPoint(e.getPoint()), imageRow, pressed)) {
            case POINTER -> Cursor.getPredefinedCursor(Cursor.HAND_CURSOR);
            case OPEN_HAND -> UIGlobals.openHandCursor;
            case CLOSED_HAND -> UIGlobals.closedHandCursor;
            case ARROW -> Cursor.getDefaultCursor();
        });
    }

    private void selectExistingRow(int preferredRow) {
        int rowCount = grid.getRowCount();
        if (rowCount == 0) {
            Layers.setSelection(List.of()); // nothing left to fan edits out to
            sections.setSelectedLayer(null);
            return;
        }
        int row = Math.min(preferredRow, rowCount - 1);
        grid.getSelectionModel().setSelectionInterval(row, row);
        refreshSelectedOptionsPanel();
    }

    private void refreshSelectedOptionsPanel() {
        if (crossClearing)
            return; // we are the table being cleared, not the one being selected
        crossClearing = true;
        try {
            for (LayersPanel other : panels)
                if (other != this)
                    other.grid.clearSelection();
        } finally {
            crossClearing = false;
        }

        List<Layer> picked = selectedLayers();
        Layers.setSelection(picked); // so a filter panel can fan an edit out across the selection
        sections.setSelection(picked);
    }

    public void setSelectedLayer(@Nullable Layer layer) {
        sections.setSelectedLayer(layer);
    }

    /**
     * Size the list to every row it holds. There is no other height it is allowed to be.
     *
     * <p>It used to open at a nine-row window with a drag handle under it, which meant a list
     * could have members you could not see and no sign on screen that it did: a scrollbar inside
     * a sidebar that is itself scrollable reads as the end of the list, not as more of it. Layers
     * and overlays are short lists of things you are working on, and the whole point of the panel
     * is to see what is loaded. So the list is exactly as tall as its contents, always, and the
     * sidebar's own scrollbar is the one that deals with a long stack.
     */
    @Override
    public void addNotify() {
        super.addNotify();
        // Refit on the way onto the screen. The constructor sizes for the rows the table has THEN,
        // which for a session whose layers were restored before this panel existed is none of
        // them: no insert event ever arrives afterwards, so the list stayed at its opening height
        // with the next section's header drawn across the first row.
        showAllRows();
    }

    /**
     * Rigid: exactly as tall as its rows, and not to be compressed or stretched.
     *
     * <p>This is what the truncation was. A layer list's natural minimum is a JScrollPane's, which
     * is a few pixels, so it was the first thing crushed whenever anything upstream ran short of
     * room. Measured 2026-09-11: the image-layer list wanted 101 px for five rows, its parent
     * BoxLayout was handed 51 where it wanted 143, and the list was squeezed to its minimum of 9
     * while the fixed-height panel beside it kept all 42 of its own. Nine pixels of a twenty-pixel
     * row is the sliver that the next section's header appeared to be drawn across.
     *
     * <p>So it declines to compress. The shortfall now goes where it belongs: the section keeps
     * its height, the stack gets taller than the sidebar, and the sidebar's own scrollbar deals
     * with it, which is the one place a scrollbar means "there is more" rather than "this is the
     * end". Maximum too, or a stretch would leave empty rows below the last layer.
     *
     * <p>HEIGHT only, in both. The preferred width here is 0, because showAllRows asks for a width
     * of -1 and lets weightx stretch the list to whatever the sidebar is; pinning the maximum to
     * the preferred size wholesale therefore pinned the width to zero as well, and the list
     * reserved its full height and drew nothing in it. Width stays free at both ends: unbounded
     * above, and zero below, which is what SqueezeView needs to squeeze a sidebar narrower than
     * the labels inside it claim to need.
     */
    @Override
    public Dimension getMinimumSize() {
        return new Dimension(0, getPreferredSize().height);
    }

    @Override
    public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }

    private Layer.Kind kind;
    private int timeWidth;

    /**
     * Overlay, camera and scene lists have times for few of their rows, and often none: the time
     * column reserved its full width regardless and their names were cut to "Connec...". Those
     * lists give it the room only while a row has a time to show. Image lists always do.
     */
    private void fitTimeColumn() {
        if (kind == null || kind == Layer.Kind.IMAGE)
            return;
        boolean any = false;
        for (int r = 0; r < grid.getRowCount() && !any; r++)
            if (grid.getValueAt(r, TIME_COL) instanceof Layer layer) {
                String t = layer.getTimeString();
                any = t != null && !t.isBlank();
            }
        var col = grid.getColumnModel().getColumn(TIME_COL);
        int w = any ? timeWidth : 0;
        if (col.getMinWidth() == w && col.getMaxWidth() == (any ? Integer.MAX_VALUE : 0))
            return;
        col.setMinWidth(w);
        col.setMaxWidth(any ? Integer.MAX_VALUE : 0);
        col.setPreferredWidth(w);
    }

    public void showAllRows() {
        if (jsp == null)
            return;
        jsp.setPreferredSize(new Dimension(-1, grid.getRowHeight() * Math.max(grid.getRowCount(), 1) + 1));
        jsp.revalidate();
        revalidate();
    }

}
