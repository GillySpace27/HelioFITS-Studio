package org.helioviewer.jhv.app;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

import org.helioviewer.jhv.io.DataSources;
import org.helioviewer.jhv.io.Directories;

@SuppressWarnings("serial")
public class Settings {

    private static final Path userPath = Path.of(Directories.SETTINGS.getPath(), "user.properties");
    private static final Properties defaults = new Properties() {
        {
            setProperty("startup.sampHub", "true");
            setProperty("api.enabled", "false");
            setProperty("api.confirmDestructive", "true");
            setProperty("display.normalizeAIA", "true");
            setProperty("display.normalizeRadius", "false");
            setProperty("display.statusbar.visible", "true");
            setProperty("display.toolbar", "iconandtext");
            setProperty("display.toolbar.visible", "true");
            setProperty("display.time", "Observer");
            setProperty("display.creditLine", "false");
            setProperty("video.format", "H264");
            setProperty("dataSources.defaultServer", "IAS");
            setProperty("study.previewOnSelect", "true"); // StudyPanel.PREVIEW_KEY
            setProperty("export.renameOldSidecars", "true"); // ProcessingRecord.RENAME_KEY
        }
    };

    /**
     * Gilly's arrangement of the toolbar, sidebars, sections and palettes, shipped as the default
     * (2026-10-06). A home with no settings file, or one that lost these keys, used to open with
     * the palettes hidden and the toolbar in upstream's order until each was put back by hand.
     * Only defaults: anything the user's own file sets wins, and nothing here is ever written to it.
     */
    static final String LAYOUT_PRESET = "/settings/layout-defaults.properties";

    static {
        try (java.io.InputStream in = Settings.class.getResourceAsStream(LAYOUT_PRESET)) {
            if (in != null) {
                Properties preset = new Properties();
                preset.load(in);
                for (String key : preset.stringPropertyNames())
                    if (isLayoutKey(key))
                        defaults.setProperty(key, preset.getProperty(key));
            }
        } catch (java.io.IOException e) {
            // Not logged: this runs before the log exists. Without the preset the old defaults stand.
        }
    }

    /**
     * Whether a key describes the layout, and so may come from the preset. Nothing else may: not a
     * path, a server, a window position for someone else's screen, or a token. Nor a section
     * named after a layer ("LASCO C2 Layer Options", "3 Layers Selected"): those follow whatever
     * data was open when the file was written, not the layout.
     */
    static boolean isLayoutKey(String key) {
        if (key.startsWith("ui.section.") && !key.equals("ui.section.Layer_Options")
                && (key.endsWith("_Layer_Options") || key.matches("ui\\.section\\.\\d+_Layers_Selected")))
            return false;
        return key.startsWith("ui.toolbar.") || key.startsWith("ui.palette.") || key.startsWith("ui.section.")
                || key.equals("ui.rightSidebarOrder") || key.equals("ui.sidebarWidth") || key.equals("ui.rightSidebarWidth")
                || key.equals("ui.sidebarCollapsed") || key.equals("ui.rightSidebarCollapsed") || key.equals("ui.panelsLocked")
                || key.equals("display.toolbar") || key.equals("display.toolbar.visible")
                || key.equals("display.statusbar.visible") || key.equals("display.plugins");
    }
    private static final Properties settings = new Properties(defaults);
    private static final java.util.concurrent.atomic.AtomicLong version = new java.util.concurrent.atomic.AtomicLong();

    /** Increments whenever any setting changes, so hot-path caches can validate in one read. */
    public static long version() {
        return version.get();
    }
    /**
     * Whether this process has read the settings file. Until it has, nothing may be written over it.
     *
     * <p>write() stores the whole table, so a process that never called load() stores a table holding
     * only the keys it set itself, and the atomic move then puts that in place of the user's file. The
     * application always loads first, but the self-checks in extra/test run the same classes in their
     * own JVMs and most of them never isolate user.home: one of them setting display.skyBase left
     * Gilly's settings as that one line on 2026-09-11, toolbar order, sidebars and palettes included.
     * Hence the dashboard "not keeping" its configuration. The move made a torn write impossible; this
     * makes a write from a process that never saw the file impossible.
     */
    private static boolean loaded;
    private static final java.util.concurrent.atomic.AtomicBoolean fresh = new java.util.concurrent.atomic.AtomicBoolean();

    /** Whether load() found no settings file: the first launch of a new installation. */
    public static boolean isFresh() {
        return fresh.get();
    }

    public static void load() {
        if (Files.exists(userPath)) {
            try (BufferedReader reader = Files.newBufferedReader(userPath)) {
                settings.load(reader);
                version.incrementAndGet();
                loaded = true;
            } catch (Exception e) {
                Log.warn(e); // not loaded: an unreadable file is kept for the user, never replaced by a blank table
            }
            if (loaded)
                keepDailyCopy();
        } else
            fresh.set(loaded = true); // nothing there to lose

        String local = getProperty("path.local"); // where the Open dialogs start: the downloads folder until another one is used
        if (local == null || Directories.isOwnDownloads(local))
            setProperty("path.local", Directories.DOWNLOADS.getPath());
        if (getProperty("path.state") == null)
            setProperty("path.state", Directories.STATES.getPath());
        String server = getProperty("dataSources.defaultServer");
        if (DataSources.getServer(server) == null)
            setProperty("dataSources.defaultServer", "IAS");
    }

    /**
     * One copy of the file per day it is loaded, the last seven kept, beside it.
     *
     * <p>The guard in write() stops the one cause of lost settings that has been identified. On
     * 2026-09-12 the file lost its toolbar order, every palette's sidebar and the panel lock again,
     * between 18:09 and 18:21, and which process did it was never established. This is for that
     * kind of day: whatever did it, yesterday's file, and this morning's, are still there to put
     * back. A copy per day rather than per launch, because a launch after the damage would
     * otherwise copy the damage over the last good one.
     */
    private static void keepDailyCopy() {
        Path today = userPath.resolveSibling("user.properties." + java.time.LocalDate.now());
        try {
            if (!Files.exists(today))
                Files.copy(userPath, today);
            try (java.util.stream.Stream<Path> siblings = Files.list(userPath.getParent())) {
                siblings.map(p -> p.getFileName().toString())
                        .filter(n -> n.matches("user\\.properties\\.\\d{4}-\\d{2}-\\d{2}"))
                        .sorted(java.util.Comparator.reverseOrder()) // ISO dates sort as dates
                        .skip(7)
                        .forEach(n -> {
                            try {
                                Files.delete(userPath.resolveSibling(n));
                            } catch (Exception ignored) {
                                // an old copy left behind costs a kilobyte
                            }
                        });
            }
        } catch (Exception e) {
            Log.warn(e); // never a reason not to start
        }
    }

    public static void setProperty(String key, String val) {
        // Against the user's own value, not the default: a choice that happens to equal today's
        // default is still a choice, and must survive the default changing (the layout preset).
        if (!val.equals(settings.get(key))) {
            settings.setProperty(key, val);
            version.incrementAndGet();
            write();
        }
    }

    /** How many times the file has been asked to be written, for a check that counts them. */
    public static final java.util.concurrent.atomic.LongAdder WRITES = new java.util.concurrent.atomic.LongAdder();

    /** Set several settings with one write. */
    public static void setProperties(java.util.Map<String, String> values) {
        boolean changed = false;
        for (java.util.Map.Entry<String, String> e : values.entrySet())
            if (!e.getValue().equals(settings.get(e.getKey()))) {
                settings.setProperty(e.getKey(), e.getValue());
                changed = true;
            }
        if (changed) {
            version.incrementAndGet();
            write();
        }
    }

    /** The user's own settings, defaults left out, in key order: what GlobalPreferences saves. */
    public static java.util.Map<String, String> own() {
        java.util.Map<String, String> m = new java.util.TreeMap<>();
        for (java.util.Map.Entry<Object, Object> e : settings.entrySet())
            m.put((String) e.getKey(), (String) e.getValue());
        return m;
    }

    /**
     * Write every setting through a temporary file and move it into place.
     *
     * <p>This used to open the real file directly, which truncates it before a single byte is
     * written. Every preference in the application goes through here, and some of them are written
     * on a timer while the window is being dragged, so the window in which the file is empty is
     * open often. A quit, a crash or a kill landing inside it left an empty user.properties, the
     * next launch read no settings at all, and each component then wrote its own key back into an
     * otherwise blank file: the HDR mapping, the interpolation, the open palettes, the panel
     * sections and the recent sessions were simply gone. Seen on 2026-09-05, 17 keys down to 10.
     * A move is atomic, so a reader sees either the old file or the new one.
     */
    private static void write() {
        WRITES.increment();
        // Silently, not with a warning: the process that reaches this is a check or a tool, where the
        // in-memory value is all it wanted, and logging would open a log file in the real home too.
        if (!loaded && Files.exists(userPath))
            return;
        Path temp = userPath.resolveSibling("user.properties.tmp");
        try {
            try (BufferedWriter writer = Files.newBufferedWriter(temp)) {
                settings.store(writer, null);
            }
            try {
                Files.move(temp, userPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) { // e.g. across filesystems
                Files.move(temp, userPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            Log.warn(e);
            try {
                Files.deleteIfExists(temp);
            } catch (Exception ignored) {
                // nothing useful to do; a stale temp is harmless and the next write replaces it
            }
        }
    }

    public static String getProperty(String key) {
        return settings.getProperty(key);
    }

    /** Whether the user's own settings hold this key, as opposed to it coming from a default. */
    public static boolean isSet(String key) {
        return settings.containsKey(key);
    }

    /**
     * One setting, read straight off disk before {@link #load} has run.
     *
     * <p>macOS fixes the application's appearance when the Cocoa application starts, which is
     * before the data sources and therefore before the settings can be loaded (see
     * {@link Theme#startupIsDark}). Nothing else should need this: everything that runs after
     * start-up reads the loaded table.
     */
    static String peekProperty(String key) {
        if (!Files.isReadable(userPath))
            return null;
        Properties peek = new Properties();
        try (BufferedReader reader = Files.newBufferedReader(userPath)) {
            peek.load(reader);
        } catch (Exception e) {
            return null;
        }
        return peek.getProperty(key);
    }

}
