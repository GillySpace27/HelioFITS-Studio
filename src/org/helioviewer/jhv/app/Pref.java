package org.helioviewer.jhv.app;

/**
 * Every key in the settings table ({@link Settings}, {@code user.properties}), with its type and its
 * scope: the one place that says what keys exist (HS-24 Tasks 1 and 4, Gilly 2026-12-15).
 *
 * <p>The code still reads and writes through {@link Settings#getProperty} and
 * {@link Settings#setProperty} with its own constants; this table does not replace them. What keeps
 * it honest is {@code extra/test/PrefRegistryCheck}: it finds every settings call in src/, resolves
 * each key, and fails on a key used but not registered here, on a key registered here that nothing
 * uses any more, and on a scope that disagrees with what {@link GlobalPreferences} lets travel.
 *
 * <p>Scope says where a value belongs:
 * <ul>
 * <li>{@link Scope#SHARED}: a preference that means the same on any computer, and travels in the
 * default global-preferences export;</li>
 * <li>{@link Scope#PATH}: a file or folder on this computer; travels only when the person asks for
 * paths;</li>
 * <li>{@link Scope#MACHINE}: bound to this computer, this screen or this moment (window bounds, the
 * last update check, a one-time migration marker, a cache size); never travels;</li>
 * <li>{@link Scope#SECRET}: a login, an identity or a security switch; never travels and never goes
 * in a file meant for someone else.</li>
 * </ul>
 * The scopes were first taken from {@link GlobalPreferences#classify} (2026-12-15), with the proxy
 * login, the feedback install id, the MLSO user name and the local API switch raised from MACHINE to
 * SECRET.
 *
 * <p>A key ending in a dot is a prefix family: the code makes the rest of the key at run time from an
 * id or a title, so the family stands for all of them. A family's type and scope are those of most of
 * its members, not a promise about each: {@code ui.palette.} holds booleans, sidebar names and sizes,
 * and a {@code ui.section.} key named after a layer ("LASCO C2 Layer Options") follows the data, so
 * GlobalPreferences holds it back although the family is SHARED. For one member, ask
 * {@link GlobalPreferences#classify}.
 */
public enum Pref {

    ACTIVITY_LIGHTS("activity.lights", Type.BOOL, Scope.SHARED),
    ACTIVITY_OS_COUNTERS("activity.osCounters", Type.BOOL, Scope.SHARED),
    ANALYSIS_REGION("analysis.region", Type.STRING, Scope.MACHINE),
    ANALYSIS_STATISTIC("analysis.statistic", Type.CHOICE, Scope.MACHINE),
    ANNOTATION_SHIFT_HINT_SHOWN("annotation.shiftHint.shown", Type.BOOL, Scope.MACHINE),
    API_APPROVE_MINUTES("api.approveMinutes", Type.INT, Scope.SHARED),
    API_CONFIRM_DESTRUCTIVE("api.confirmDestructive", Type.BOOL, Scope.SHARED),
    API_ENABLED("api.enabled", Type.BOOL, Scope.SECRET),
    API_GLOW("api.glow", Type.BOOL, Scope.SHARED),
    API_GLOW_LINGER_SECONDS("api.glowLingerSeconds", Type.INT, Scope.SHARED),
    API_PERMISSION("api.permission", Type.CHOICE, Scope.SHARED),
    CACHE_MAX_GB("cache.maxGB", Type.DOUBLE, Scope.MACHINE),
    CANVAS_KEYS_DEGREES_PER_SECOND("canvasKeys.degreesPerSecond", Type.DOUBLE, Scope.SHARED),
    CANVAS_KEYS_INVERT("canvasKeys.invert", Type.BOOL, Scope.SHARED),
    CANVAS_KEYS_PAN_FAST_FACTOR("canvasKeys.panFastFactor", Type.DOUBLE, Scope.SHARED),
    CANVAS_KEYS_PAN_FINE_FACTOR("canvasKeys.panFineFactor", Type.DOUBLE, Scope.SHARED),
    CANVAS_KEYS_PAN_PIXELS_PER_SECOND("canvasKeys.panPixelsPerSecond", Type.DOUBLE, Scope.SHARED),
    CANVAS_KEYS_PAN_RAMP_SECONDS("canvasKeys.panRampSeconds", Type.DOUBLE, Scope.SHARED),
    CANVAS_KEYS_TOOL_MOMENTARY("canvasKeys.toolMomentary", Type.BOOL, Scope.SHARED),
    CANVAS_KEYS_ZOOM_ON_FV("canvasKeys.zoomOnFV", Type.STRING, Scope.SHARED),
    CME_MEASURE_FRONT("cme.measureFront", Type.BOOL, Scope.SHARED),
    CONTACTSHEET_BACKGROUND("contactsheet.background", Type.STRING, Scope.MACHINE),
    CONTACTSHEET_GUTTER("contactsheet.gutter", Type.INT, Scope.MACHINE),
    CONTACTSHEET_LABELS("contactsheet.labels", Type.BOOL, Scope.MACHINE),
    CONTACTSHEET_TILE("contactsheet.tile", Type.INT, Scope.MACHINE),
    DATA_SOURCES_DEFAULT_SERVER("dataSources.defaultServer", Type.STRING, Scope.SHARED),
    DECODE_THREADS("decode.threads", Type.INT, Scope.MACHINE),
    DISPLAY_ANIMATE_PROJECTION_CHANGES("display.animateProjectionChanges", Type.BOOL, Scope.SHARED),
    DISPLAY_ANIMATE_SURFACE_CHANGES("display.animateSurfaceChanges", Type.BOOL, Scope.SHARED),
    DISPLAY_AUTO_RESET_VIEW("display.autoResetView", Type.BOOL, Scope.SHARED),
    DISPLAY_BODY_SCALE("display.bodyScale", Type.DOUBLE, Scope.SHARED),
    DISPLAY_CREDIT_LINE("display.creditLine", Type.BOOL, Scope.SHARED),
    DISPLAY_DEEP_COLOR_CANVAS("display.deepColorCanvas", Type.BOOL, Scope.SHARED),
    DISPLAY_DETAIL_SCALE("display.detailScale", Type.DOUBLE, Scope.SHARED),
    DISPLAY_DISK_SCALE("display.diskScale", Type.DOUBLE, Scope.SHARED),
    DISPLAY_DITHER("display.dither", Type.BOOL, Scope.SHARED),
    DISPLAY_EDR_CANVAS("display.edrCanvas", Type.BOOL, Scope.SHARED),
    DISPLAY_FIT_NEW_MULTIVIEW_LAYERS("display.fitNewMultiviewLayers", Type.BOOL, Scope.SHARED),
    DISPLAY_HDR_GAIN("display.hdrGain", Type.STRING, Scope.SHARED),
    DISPLAY_HDR_GAIN_BEFORE_OFF("display.hdrGainBeforeOff", Type.STRING, Scope.SHARED),
    DISPLAY_HDR_IN_RANGE("display.hdrInRange", Type.DOUBLE, Scope.SHARED),
    DISPLAY_HDR_KNEE("display.hdrKnee", Type.DOUBLE, Scope.SHARED),
    DISPLAY_HDR_MODE("display.hdrMode", Type.CHOICE, Scope.SHARED),
    DISPLAY_HEADING_SCALE("display.headingScale", Type.DOUBLE, Scope.SHARED),
    DISPLAY_INTERACTION("display.interaction", Type.CHOICE, Scope.SHARED),
    DISPLAY_JHV_SCALE("display.jhvScale", Type.BOOL, Scope.SHARED),
    DISPLAY_LASCO_BACKGROUND("display.lascoBackground", Type.BOOL, Scope.SHARED),
    DISPLAY_NORMALIZE_AIA("display.normalizeAIA", Type.BOOL, Scope.SHARED),
    DISPLAY_NORMALIZE_RADIUS("display.normalizeRadius", Type.BOOL, Scope.SHARED),
    /** Named only by GlobalPreferences' never-travels list; nothing in src/ reads or writes it now. */
    DISPLAY_PERSISTED_BOUNDS("display.persistedBounds", Type.STRING, Scope.MACHINE),
    DISPLAY_PLUGINS("display.plugins", Type.BOOL, Scope.SHARED),
    DISPLAY_SEPARATE_MULTIVIEW_ZOOM("display.separateMultiviewZoom", Type.BOOL, Scope.SHARED),
    DISPLAY_SHOW_CLIPPING("display.showClipping", Type.BOOL, Scope.SHARED),
    DISPLAY_SHOW_PIXEL_DENSITY("display.showPixelDensity", Type.BOOL, Scope.SHARED),
    DISPLAY_SKY_BASE("display.skyBase", Type.CHOICE, Scope.SHARED),
    DISPLAY_SKY_COMPOSE("display.skyCompose", Type.BOOL, Scope.SHARED),
    DISPLAY_SKY_FIELD("display.skyField", Type.DOUBLE, Scope.SHARED),
    DISPLAY_SKY_LOOK_LAT("display.skyLookLat", Type.DOUBLE, Scope.SHARED),
    DISPLAY_SKY_LOOK_LON("display.skyLookLon", Type.DOUBLE, Scope.SHARED),
    DISPLAY_SKY_PROJECTION("display.skyProjection", Type.CHOICE, Scope.SHARED),
    DISPLAY_STATUSBAR_VISIBLE("display.statusbar.visible", Type.BOOL, Scope.SHARED),
    DISPLAY_TEXT_SCALE("display.textScale", Type.DOUBLE, Scope.SHARED),
    DISPLAY_THEME("display.theme", Type.STRING, Scope.SHARED),
    DISPLAY_THEME_DARK("display.theme.dark", Type.STRING, Scope.SHARED),
    DISPLAY_THEME_LIGHT("display.theme.light", Type.STRING, Scope.SHARED),
    DISPLAY_THEME_MODE("display.themeMode", Type.STRING, Scope.SHARED),
    DISPLAY_TIME("display.time", Type.CHOICE, Scope.SHARED),
    DISPLAY_TOOLBAR("display.toolbar", Type.CHOICE, Scope.SHARED),
    DISPLAY_TOOLBAR_VISIBLE("display.toolbar.visible", Type.BOOL, Scope.SHARED),
    DISPLAY_UI_SCALE("display.uiScale", Type.DOUBLE, Scope.SHARED),
    EXPORT_RENAME_OLD_SIDECARS("export.renameOldSidecars", Type.BOOL, Scope.SHARED),
    FEEDBACK_ENDPOINT("feedback.endpoint", Type.STRING, Scope.MACHINE),
    FEEDBACK_INSTALL_ID("feedback.installId", Type.STRING, Scope.SECRET),
    FITS_CORE("fits.core", Type.STRING, Scope.MACHINE),
    FITSCORE_CACHE_IMPORTED("fitscore.cacheImported", Type.STRING, Scope.MACHINE),
    FITSCORE_CACHE_MOVED("fitscore.cacheMoved", Type.STRING, Scope.MACHINE),
    FITSLIBRARY_AUTO_CREATED("fitslibrary.autoCreated", Type.STRING, Scope.MACHINE),
    FITSLIBRARY_HIDDEN_COLUMNS("fitslibrary.hiddenColumns", Type.STRING, Scope.SHARED),
    HELIAD_CACHE_IMPORTED("heliad.cacheImported", Type.STRING, Scope.MACHINE),
    HELIAD_HIDDEN_COLUMNS("heliad.hiddenColumns", Type.STRING, Scope.MACHINE),
    IDENTIFY_BOLD_OPACITY("identify.bold.opacity", Type.DOUBLE, Scope.SHARED),
    IDENTIFY_BOLD_SATURATION("identify.bold.saturation", Type.DOUBLE, Scope.SHARED),
    IDENTIFY_BOLD_SHADOW("identify.bold.shadow", Type.DOUBLE, Scope.SHARED),
    IDENTIFY_BOLD_WIDTH("identify.bold.width", Type.DOUBLE, Scope.SHARED),
    IDENTIFY_CALENDAR_FIELD("identify.calendar.field", Type.CHOICE, Scope.SHARED),
    IDENTIFY_CALENDAR_HIDE("identify.calendar.hide", Type.CHOICE, Scope.SHARED),
    IDENTIFY_COMET_GLYPH("identify.comet.glyph", Type.BOOL, Scope.SHARED),
    IDENTIFY_DATA_CLUSTERS("identify.data.clusters", Type.BOOL, Scope.SHARED),
    IDENTIFY_DATA_CMES("identify.data.cmes", Type.BOOL, Scope.SHARED),
    IDENTIFY_DATA_COMETS("identify.data.comets", Type.BOOL, Scope.SHARED),
    IDENTIFY_DATA_DEEP_SKY_MAX_MAGNITUDE("identify.data.deepSky.maxMagnitude", Type.DOUBLE, Scope.SHARED),
    IDENTIFY_DATA_GALAXIES("identify.data.galaxies", Type.BOOL, Scope.SHARED),
    IDENTIFY_DATA_NEBULAE("identify.data.nebulae", Type.BOOL, Scope.SHARED),
    IDENTIFY_EARTH_OBSERVER_UNCERTAINTY_KM("identify.earthObserverUncertaintyKm", Type.DOUBLE, Scope.SHARED),
    IDENTIFY_ENABLED("identify.enabled", Type.BOOL, Scope.SHARED),
    IDENTIFY_GLOW("identify.glow", Type.BOOL, Scope.SHARED),
    IDENTIFY_HIGHLIGHT_ALL("identify.highlightAll", Type.BOOL, Scope.SHARED),
    IDENTIFY_HIGHLIGHT_ALL_INSIDE_CROP("identify.highlightAll.insideCrop", Type.BOOL, Scope.SHARED),
    IDENTIFY_ICON_BY_KIND("identify.icon.byKind", Type.BOOL, Scope.SHARED),
    IDENTIFY_ICON_COLOR("identify.icon.color", Type.STRING, Scope.SHARED),
    IDENTIFY_LIGHT_TIME("identify.lightTime", Type.BOOL, Scope.SHARED),
    IDENTIFY_PLUTO("identify.pluto", Type.BOOL, Scope.SHARED),
    IDENTIFY_PULSE("identify.pulse", Type.BOOL, Scope.SHARED),
    IDENTIFY_STAR_NAMES_BAYER("identify.starNames.bayer", Type.BOOL, Scope.SHARED),
    IDENTIFY_STAR_NAMES_IAU("identify.starNames.iau", Type.BOOL, Scope.SHARED),
    IDENTIFY_STARS("identify.stars", Type.BOOL, Scope.SHARED),
    IDENTIFY_STARS_MAX_MAGNITUDE("identify.stars.maxMagnitude", Type.DOUBLE, Scope.SHARED),
    IDENTIFY_SYMBOLS_ALWAYS("identify.symbols.always", Type.BOOL, Scope.SHARED),
    IDENTIFY_SYMBOLS_INSTEAD("identify.symbols.instead", Type.BOOL, Scope.SHARED),
    IDENTIFY_TOLERANCE_PIXELS("identify.tolerancePixels", Type.DOUBLE, Scope.SHARED),
    IDENTIFY_TOOLTIP("identify.tooltip", Type.BOOL, Scope.SHARED),
    IDENTIFY_TOOLTIP_BY_KIND("identify.tooltip.byKind", Type.BOOL, Scope.SHARED),
    IDENTIFY_TOOLTIP_DETAILS("identify.tooltip.details", Type.BOOL, Scope.SHARED),
    IDENTIFY_TOOLTIP_DWELL_MILLIS("identify.tooltipDwellMillis", Type.DOUBLE, Scope.SHARED),
    KEYS_PANEL_DEFAULTS("keys.panelDefaults", Type.STRING, Scope.SHARED),
    LOAD_CHUNK_MODE("load.chunkMode", Type.CHOICE, Scope.SHARED),
    LOAD_CONFIRM_FRAMES("load.confirmFrames", Type.INT, Scope.SHARED),
    LOAD_CONFIRM_MB("load.confirmMB", Type.INT, Scope.SHARED),
    LOAD_FETCHERS("load.fetchers", Type.INT, Scope.SHARED),
    LOG_COLOR("log.color", Type.BOOL, Scope.MACHINE),
    LOG_WRAP("log.wrap", Type.BOOL, Scope.MACHINE),
    MEMORY_GPU_TEXTURE_CACHE_MB("memory.gpuTextureCacheMB", Type.INT, Scope.MACHINE),
    MEMORY_SHARE_PERCENT("memory.sharePercent", Type.INT, Scope.MACHINE),
    MLSO_USERNAME("mlso.username", Type.STRING, Scope.SECRET),
    PATH_LOCAL("path.local", Type.STRING, Scope.PATH),
    PATH_STATE("path.state", Type.STRING, Scope.PATH),
    PLAYBACK_CLOCK("playback.clock", Type.CHOICE, Scope.SHARED),
    PLAYER_SHOW_FPS_READOUT("player.show_fps_readout", Type.BOOL, Scope.SHARED),
    PREFERENCES_BACKUP_ON_EXIT("preferences.backupOnExit", Type.BOOL, Scope.SHARED),
    PRESENTATION_CONTROLS_SCREEN("presentation.controlsScreen", Type.STRING, Scope.MACHINE),
    PRESENTATION_KEEP_FLOATING_PALETTES("presentation.keepFloatingPalettes", Type.BOOL, Scope.SHARED),
    PRESENTATION_KEEP_LEFT_SIDEBAR("presentation.keepLeftSidebar", Type.BOOL, Scope.SHARED),
    PRESENTATION_KEEP_RIGHT_SIDEBAR("presentation.keepRightSidebar", Type.BOOL, Scope.SHARED),
    PRESENTATION_KEEP_TIMELINE("presentation.keepTimeline", Type.BOOL, Scope.SHARED),
    PRESENTATION_OUTPUT_SCREEN("presentation.outputScreen", Type.STRING, Scope.MACHINE),
    PROXY_PASSWORD("proxy.password", Type.STRING, Scope.SECRET),
    PROXY_USERNAME("proxy.username", Type.STRING, Scope.SECRET),
    PUNCH_LIVE("punch.live", Type.BOOL, Scope.MACHINE),
    RECENT_SESSIONS("recentSessions", Type.STRING, Scope.PATH),
    RECORD_LIVE_CHANGES("record.liveChanges", Type.BOOL, Scope.SHARED),
    SCENE_ENLARGE("scene.enlarge", Type.DOUBLE, Scope.MACHINE),
    SCENE_MIN_PIXELS("scene.minPixels", Type.DOUBLE, Scope.MACHINE),
    SESSION_CONFIRM_ON_EXIT("session.confirmOnExit", Type.BOOL, Scope.SHARED),
    SESSION_MAIN_FILE("session.mainFile", Type.STRING, Scope.PATH),
    SIBLINGS_ENABLED("siblings.enabled", Type.BOOL, Scope.MACHINE),
    SIBLINGS_PATHS("siblings.paths", Type.STRING, Scope.MACHINE),
    STARTUP_LOAD_STATE("startup.loadState", Type.STRING, Scope.PATH),
    STARTUP_MODE("startup.mode", Type.STRING, Scope.SHARED),
    STARTUP_SAMP_HUB("startup.sampHub", Type.BOOL, Scope.SHARED),
    STARTUP_WELCOME("startup.welcome", Type.CHOICE, Scope.SHARED),
    STARTUP_WELCOME_SEEN("startup.welcomeSeen", Type.BOOL, Scope.SHARED),
    STARTUP_WELCOME_VERSION("startup.welcomeVersion", Type.STRING, Scope.SHARED),
    STATE_OFFLINE_SESSIONS("state.offlineSessions", Type.BOOL, Scope.MACHINE),
    STREAM_CHOICE("stream.choice", Type.CHOICE, Scope.MACHINE),
    STREAM_DISK_GB("stream.diskGB", Type.INT, Scope.MACHINE),
    STREAM_MEMORY_MB("stream.memoryMB", Type.INT, Scope.MACHINE),
    STUDY_PREVIEW_ON_SELECT("study.previewOnSelect", Type.BOOL, Scope.SHARED),
    STUDY_RUN_LIMIT("study.runLimit", Type.INT, Scope.SHARED),
    TIPS_AT_STARTUP("tips.atStartup", Type.BOOL, Scope.SHARED),
    TIPS_LAST_SHOWN("tips.lastShown", Type.STRING, Scope.MACHINE),
    TIPS_SEEN("tips.seen", Type.STRING, Scope.SHARED),
    TIPS_SNOOZE_UNTIL("tips.snoozeUntil", Type.STRING, Scope.MACHINE),
    UI_BETA_FEATURES("ui.betaFeatures", Type.BOOL, Scope.SHARED),
    UI_INTERFACE_MODE("ui.interfaceMode", Type.CHOICE, Scope.SHARED),
    UI_PANEL_KEYS_HOLD_HINT("ui.panelKeys.holdHint", Type.BOOL, Scope.SHARED),
    UI_PANELS_LOCKED("ui.panelsLocked", Type.BOOL, Scope.SHARED),
    UI_RIGHT_SIDEBAR_COLLAPSED("ui.rightSidebarCollapsed", Type.BOOL, Scope.SHARED),
    UI_RIGHT_SIDEBAR_ORDER("ui.rightSidebarOrder", Type.STRING, Scope.SHARED),
    UI_RIGHT_SIDEBAR_WIDTH("ui.rightSidebarWidth", Type.INT, Scope.SHARED),
    UI_SIDEBAR_COLLAPSED("ui.sidebarCollapsed", Type.BOOL, Scope.SHARED),
    UI_SIDEBAR_WIDTH("ui.sidebarWidth", Type.INT, Scope.SHARED),
    UI_SIMPLIFIED_KEEPS("ui.simplifiedKeeps", Type.STRING, Scope.SHARED),
    UI_SIMPLIFIED_QUIET("ui.simplifiedQuiet", Type.BOOL, Scope.SHARED),
    UI_TOOLBAR_ORDER("ui.toolbar.order", Type.STRING, Scope.SHARED),
    UI_TOOLBAR_SEEDED("ui.toolbar.seeded", Type.STRING, Scope.SHARED),
    UI_TOUR_OFFERED("ui.tourOffered", Type.BOOL, Scope.SHARED),
    UI_VISIBILITY_ENABLED("ui.visibility.enabled", Type.BOOL, Scope.SHARED),
    UI_VISIBILITY_HEADERS("ui.visibility.headers", Type.BOOL, Scope.SHARED),
    UI_VISIBILITY_HEADERS_RULE("ui.visibility.headers.rule", Type.BOOL, Scope.SHARED),
    UI_VISIBILITY_HEADERS_SPACING("ui.visibility.headers.spacing", Type.BOOL, Scope.SHARED),
    UI_VISIBILITY_HEADERS_TITLE("ui.visibility.headers.title", Type.BOOL, Scope.SHARED),
    UI_VISIBILITY_HOVER("ui.visibility.hover", Type.BOOL, Scope.SHARED),
    UI_VISIBILITY_NUMBERS("ui.visibility.numbers", Type.BOOL, Scope.SHARED),
    UI_VISIBILITY_SCROLLBAR("ui.visibility.scrollbar", Type.INT, Scope.SHARED),
    UI_VISIBILITY_SHADOW("ui.visibility.shadow", Type.BOOL, Scope.SHARED),
    UI_VISIBILITY_STRIPE("ui.visibility.stripe", Type.BOOL, Scope.SHARED),
    UI_WINDOW_BOUNDS("ui.windowBounds", Type.STRING, Scope.MACHINE),
    UPDATE_CHECK_AT_STARTUP("update.checkAtStartup", Type.BOOL, Scope.SHARED),
    UPDATE_LAST_CHECK("update.lastCheck", Type.INT, Scope.MACHINE),
    UPDATE_SKIP_VERSION("update.skipVersion", Type.STRING, Scope.MACHINE),
    VIDEO_ALL_INTRA("video.allIntra", Type.BOOL, Scope.SHARED),
    VIDEO_BUNDLE_DATA("video.bundleData", Type.BOOL, Scope.SHARED),
    VIDEO_CHROMA("video.chroma", Type.CHOICE, Scope.SHARED),
    VIDEO_DEPTH("video.depth", Type.CHOICE, Scope.SHARED),
    VIDEO_FORMAT("video.format", Type.CHOICE, Scope.SHARED),
    VIDEO_RECORD_TIMELINES("video.recordTimelines", Type.BOOL, Scope.SHARED),

    // Prefix families: keys made at run time from an id or a title. Each ends with a dot.
    /** One key binding per canvas command id, CanvasKeys. */
    CANVAS_KEYS_FAMILY("canvasKeys.", Type.STRING, Scope.SHARED),
    /** Whether Simplified hides a command, by action id: the person's own choice, InterfaceMode. */
    HIDE_FAMILY("hide.", Type.STRING, Scope.SHARED),
    /** One key binding per action id, KeyBindings. */
    KEYS_FAMILY("keys.", Type.STRING, Scope.SHARED),
    /** Whether each plugin is on, by plugin name. */
    PLUGINS_FAMILY("plugins.", Type.STRING, Scope.SHARED),
    /** Per palette title: open, .shown, .sidebar, .size. */
    UI_PALETTE_FAMILY("ui.palette.", Type.STRING, Scope.SHARED),
    /** Per collapsible section title: expanded. */
    UI_SECTION_FAMILY("ui.section.", Type.STRING, Scope.SHARED);

    /** What a value is, as text in the table. */
    public enum Type {
        STRING, BOOL, INT, DOUBLE,
        /** The name of one of a fixed set of options (an enum constant, a mode, a format). */
        CHOICE;

        /** Whether {@code value} reads as this type. Blank counts as unset for every type. */
        public boolean accepts(String value) {
            String v = value.strip();
            if (v.isEmpty())
                return true;
            return switch (this) {
                case STRING -> true;
                case BOOL -> v.equals("true") || v.equals("false");
                case INT -> v.matches("-?\\d{1,18}"); // read as int or long: at most 18 digits fits a long
                case DOUBLE -> v.matches("[-+]?(\\d+\\.?\\d*|\\.\\d+)([eE][-+]?\\d+)?");
                case CHOICE -> v.matches("[A-Za-z0-9_\\-]+");
            };
        }
    }

    /** Where a value belongs; see the class comment. */
    public enum Scope { SHARED, PATH, MACHINE, SECRET }

    public final String key;
    public final Type type;
    public final Scope scope;
    /** Whether this entry is a prefix family (its key ends with a dot). */
    public final boolean family;

    Pref(String key, Type type, Scope scope) {
        this.key = key;
        this.type = type;
        this.scope = scope;
        this.family = key.endsWith(".");
    }

    /** The entry for a full key: its own, or else the family it belongs to; null when unregistered. */
    public static Pref lookup(String key) {
        for (Pref p : values())
            if (!p.family && p.key.equals(key))
                return p;
        return family(key);
    }

    /** The family whose prefix starts {@code prefix}, or null. */
    public static Pref family(String prefix) {
        for (Pref p : values())
            if (p.family && prefix.startsWith(p.key))
                return p;
        return null;
    }

    /** Whether any registered key starts with {@code prefix}. */
    public static boolean namespace(String prefix) {
        for (Pref p : values())
            if (p.key.startsWith(prefix))
                return true;
        return false;
    }
}
