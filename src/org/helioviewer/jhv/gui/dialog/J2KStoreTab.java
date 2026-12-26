package org.helioviewer.jhv.gui.dialog;

import java.awt.BorderLayout;
import java.time.format.DateTimeFormatter;
import java.util.List;

import javax.annotation.Nullable;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

import org.helioviewer.jhv.app.Message;
import org.helioviewer.jhv.gui.DesktopIntegration;
import org.helioviewer.jhv.io.DataSources;
import org.helioviewer.jhv.thread.Task;
import org.helioviewer.jhv.time.TimeUtils;
import org.helioviewer.jhv.view.j2k.jpip.JPIPStore;

/**
 * The Cache Manager's Helioviewer tab: the JPEG 2000 frames every Studio on this computer shares
 * ({@link JPIPStore}), one row per source, to see, reveal or delete. Nothing else ever deletes them.
 */
@SuppressWarnings("serial")
final class J2KStoreTab extends JPanel {

    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final JLabel status = new JLabel(" ");

    J2KStoreTab(Runnable onSelection) {
        super(new BorderLayout());
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setAutoCreateRowSorter(true);
        table.setFillsViewportHeight(true);
        table.setDefaultRenderer(Long.class, new DefaultTableCellRenderer() {
            {
                setHorizontalAlignment(TRAILING);
            }

            @Override
            protected void setValue(Object value) { // the model keeps bytes, so the column sorts by size
                setText(value instanceof Size s ? s.toString() : value == null ? "" : String.format("%,d", value));
            }
        });
        table.setDefaultRenderer(Size.class, table.getDefaultRenderer(Long.class));
        table.getSelectionModel().addListSelectionListener(e -> onSelection.run()); // api: none: turns the buttons on and off
        status.setBorder(BorderFactory.createEmptyBorder(4, 2, 2, 2));
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(status, BorderLayout.PAGE_END);
    }

    void rescan() {
        status.setText("Reading the saved frames...");
        Task.submitBackground("jpeg2000-store", JPIPStore::datasets, sets -> {
            model.set(sets);
            status.setText(sets.stream().mapToLong(JPIPStore.Dataset::frames).sum() + " frames · "
                    + StorageTab.format(sets.stream().mapToLong(JPIPStore.Dataset::bytes).sum()) + " · shared by every Studio on this computer");
        }, (ctx, t) -> status.setText("Could not read the saved frames: " + t.getMessage()));
    }

    @Nullable
    private JPIPStore.Dataset selected() {
        int row = table.getSelectedRow();
        return row < 0 ? null : model.sets.get(table.convertRowIndexToModel(row));
    }

    boolean hasSelection() {
        return selected() != null;
    }

    void reveal() {
        JPIPStore.Dataset set = selected();
        if (set != null)
            DesktopIntegration.reveal(set.folder().toFile());
    }

    void delete() {
        JPIPStore.Dataset set = selected();
        if (set == null)
            return;
        int answer = JOptionPane.showConfirmDialog(this,
                "Delete " + String.format("%,d", set.frames()) + " saved frames (" + StorageTab.format(set.bytes()) + ") of " + name(set) + "?\n\n"
                        + "Every Studio on this computer uses them. Sessions and export records that show them\n"
                        + "download them again, and cannot open them without a network.",
                "Delete Saved Frames", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (answer != JOptionPane.OK_OPTION)
            return;
        Task.submitBackground("jpeg2000-delete", () -> JPIPStore.delete(set), failed -> {
            if (failed > 0)
                Message.err("Dataset partly deleted", failed + " files could not be deleted; another copy of Studio may be using them.");
            rescan();
        }, "Could not delete the saved frames");
    }

    /** The catalog's name for the source once a catalog has been read, else its number. */
    static String name(JPIPStore.Dataset set) {
        String name = null;
        if (set.server() != null)
            name = DataSources.name(set.server(), set.sourceId());
        else
            for (String server : DataSources.getServers()) // an old cache did not say which server
                if (name == null)
                    name = DataSources.name(server, set.sourceId());
        return name == null ? "Source " + set.sourceId() : name;
    }

    /** Bytes that sort as a number and read as a size. */
    private record Size(long bytes) implements Comparable<Size> {
        @Override
        public int compareTo(Size other) {
            return Long.compare(bytes, other.bytes);
        }

        @Override
        public String toString() {
            return StorageTab.format(bytes);
        }
    }

    private static final class Model extends AbstractTableModel {

        private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
        private static final String[] TITLES = {"Dataset", "Server", "Frames", "First", "Last", "On disk"};
        private static final Class<?>[] TYPES = {String.class, String.class, Long.class, String.class, String.class, Size.class};

        private List<JPIPStore.Dataset> sets = List.of();

        void set(List<JPIPStore.Dataset> _sets) {
            sets = _sets;
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return sets.size();
        }

        @Override
        public int getColumnCount() {
            return TITLES.length;
        }

        @Override
        public String getColumnName(int col) {
            return TITLES[col];
        }

        @Override
        public Class<?> getColumnClass(int col) {
            return TYPES[col];
        }

        @Override
        public Object getValueAt(int row, int col) {
            JPIPStore.Dataset set = sets.get(row);
            return switch (col) {
                case 0 -> name(set);
                case 1 -> set.server() == null ? "from an older Studio" : set.server();
                case 2 -> set.frames();
                case 3 -> TimeUtils.format(MINUTE, set.start());
                case 4 -> TimeUtils.format(MINUTE, set.end());
                default -> new Size(set.bytes());
            };
        }
    }
}
