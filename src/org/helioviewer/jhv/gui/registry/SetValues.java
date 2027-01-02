package org.helioviewer.jhv.gui.registry;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.BiConsumer;


import javax.annotation.Nullable;

import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.display.Display;
import org.helioviewer.jhv.display.DisplayController;
import org.helioviewer.jhv.display.interaction.CanvasKeys;
import org.helioviewer.jhv.image.ImageDisplaySettings;
import org.helioviewer.jhv.image.ImageProcessingSettings;
import org.helioviewer.jhv.layers.ImageLayer;
import org.helioviewer.jhv.layers.Layers;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * "Set Blend to 50%": a key that puts one setting at one value, for the controls that no single press
 * suits (a slider, a long list, a row of several). The person makes them in Settings > Keybindings with
 * Set a Value..., as many per setting as they like (Gilly, 2026-12-30).
 *
 * <p>An entry is nothing but its keybinding, kept as {@code keys.set.<setting>.<value>} ({@code none}
 * until it has a key), so Global Preferences carries it like any other. A press runs the command that a
 * script would (displaySet, viewSet, playbackSet, recordingSet, annotationSet) with that one argument, so
 * the value is checked by the same schema; an image layer's settings go to the active layer.
 */
public final class SetValues {

    /** What starts an entry's id: no command id has a dot in it. */
    public static final String ID = "set.";

    /** {@code unit} follows a number; a percentage is typed as one and passed on as a fraction. */
    private record Unit(String text, double per) {}

    private static final Unit PERCENT = new Unit("%", 0.01);
    private static final Unit FACTOR = new Unit("x", 1);
    private static final Unit RSUN = new Unit(" R\u2609", 1);
    private static final Unit PIXELS = new Unit(" px", 1);
    private static final Unit PLAIN = new Unit("", 1);

    /** One setting that can be given a value: {@code command} with {@code argument}, or {@code onLayer} for the active layer. */
    public static final class Setting {
        public final String id;
        public final String title;
        public final String where;
        private final Unit unit;
        private final String command;
        private final String argument;
        private final JSONObject schema;
        private final BiConsumer<ImageLayer, Object> onLayer;

        private Setting(String _id, String _title, String _where, Unit _unit, String _command, String _argument, JSONObject _schema, BiConsumer<ImageLayer, Object> _onLayer) {
            id = _id;
            title = _title;
            where = _where;
            unit = _unit;
            command = _command;
            argument = _argument;
            schema = _schema;
            onLayer = _onLayer;
        }

        /** The values to choose from, or empty when any number in range will do. */
        public List<String> choices() {
            if ("boolean".equals(schema.optString("type")))
                return List.of("on", "off");
            JSONArray e = schema.optJSONArray("enum");
            return e == null ? List.of() : e.toList().stream().map(Object::toString).toList();
        }

        /** A choice as people read it: helioradialUnrolled is "helioradial unrolled", and a clipping mode has a name of its own. */
        public String choice(String value) {
            if (id.equals("fitsClipping"))
                return named(ImageProcessingSettings.ClippingMode.values(), value).toString();
            return value.replace('_', ' ').replaceAll("(?<=[a-z])(?=[A-Z])", " ").toLowerCase(Locale.ROOT);
        }

        /** What to type, for the dialog. */
        public String hint() {
            JSONObject number = number();
            if (number == null)
                return "";
            String unitName = unit.text.strip();
            StringBuilder sb = new StringBuilder(unitName.isEmpty() ? "A number" : unitName.equals("x") ? "A factor" : unitName.equals("%") ? "A percentage" : "A number (" + unitName + ")");
            if (number.has("minimum") && number.has("maximum"))
                sb.append(" from ").append(plain(number.getDouble("minimum") / unit.per)).append(" to ").append(plain(number.getDouble("maximum") / unit.per));
            else if (number.has("minimum"))
                sb.append(", ").append(plain(number.getDouble("minimum") / unit.per)).append(" or more");
            else if (number.has("exclusiveMinimum"))
                sb.append(" above ").append(plain(number.getDouble("exclusiveMinimum") / unit.per));
            return sb.append(words().isEmpty() ? "" : ", or " + String.join(" or ", words())).toString();
        }

        @Nullable
        private JSONObject number() {
            if (schema.optString("type").matches("number|integer"))
                return schema;
            for (Object o : schema.optJSONArray("anyOf", new JSONArray()))
                if (o instanceof JSONObject s && s.optString("type").matches("number|integer"))
                    return s;
            return null;
        }

        private List<String> words() {
            List<String> out = new ArrayList<>();
            for (Object o : schema.optJSONArray("anyOf", new JSONArray()))
                if (o instanceof JSONObject s && s.has("enum"))
                    s.getJSONArray("enum").forEach(w -> out.add(w.toString()));
            return out;
        }

        /** The typed text as the value of an entry's id: "50 %" is "50", "Auto" is "auto". Throws with the reason when it is no value of this setting. */
        String value(String text) {
            String t = text.strip().toLowerCase(Locale.ROOT);
            for (String c : choices())
                if (c.toLowerCase(Locale.ROOT).equals(t))
                    return c;
            for (String w : words())
                if (w.toLowerCase(Locale.ROOT).equals(t))
                    return w;
            JSONObject number = number();
            if (number == null)
                throw new IllegalArgumentException(title + " is one of " + String.join(", ", choices()) + ".");
            String unitName = unit.text.strip().toLowerCase(Locale.ROOT);
            if (!unitName.isEmpty() && t.endsWith(unitName))
                t = t.substring(0, t.length() - unitName.length()).strip();
            double v;
            try {
                v = Double.parseDouble(t);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("'" + text.strip() + "' is not a value of " + title + ". " + hint() + ".");
            }
            if (!Double.isFinite(v) || number.optString("type").equals("integer") && v != Math.rint(v)
                    || !Schema.validate(new JSONObject().put("type", "object").put("properties", new JSONObject().put("v", number)), new JSONObject().put("v", argument(plain(v)))).isEmpty())
                throw new IllegalArgumentException(title + " cannot be " + plain(v) + unit.text + ". " + hint() + ".");
            return plain(v);
        }

        /** An entry's value as the command takes it: a fraction for a percentage, true for on. */
        private Object argument(String value) {
            if ("boolean".equals(schema.optString("type")))
                return value.equals("on");
            JSONObject number = number();
            if (number == null || words().contains(value))
                return value;
            double v = Double.parseDouble(value) * unit.per;
            v = Math.rint(v * 1e9) / 1e9; // 7% is 0.07, not 0.07000000000000001
            return number.optString("type").equals("integer") ? (Object) (int) v : (Object) v;
        }

        private String shown(String value) {
            boolean named = !choices().isEmpty() || words().contains(value);
            return named ? choice(value) : value + unit.text;
        }

        /** For a setting of the active layer: put {@code layer}'s at {@code value}. */
        void put(ImageLayer layer, String value) {
            onLayer.accept(layer, argument(value));
        }

        boolean isLayers() {
            return onLayer != null;
        }

        private void set(String value) {
            if (onLayer != null) {
                ImageLayer layer;
                try {
                    layer = org.helioviewer.jhv.gui.SettingCommands.activeLayer();
                } catch (IllegalStateException none) {
                    CanvasKeys.toast(title + ": " + none.getMessage());
                    return;
                }
                put(layer, value);
                org.helioviewer.jhv.layers.selector.LayerOptionSections.settingsReplaced(layer); // so its row shows the value
                Layers.fireLayerUpdated(layer);
                DisplayController.display();
            } else {
                Dispatch.Result r = Dispatch.invoke(command, new JSONObject().put(argument, argument(value)));
                if (!r.ok()) {
                    CanvasKeys.toast(title + ": " + r.message());
                    return;
                }
            }
            CanvasKeys.toast(title + ": " + shown(value));
        }

        @Override
        public String toString() { // the dialog's list
            return title + "  (" + where + ")";
        }
    }

    /** One entry: the setting, and the value a press puts it at. */
    public record Entry(String id, Setting setting, String value) {
        public String title() {
            return "Set " + setting.title + " to " + setting.shown(value);
        }

        public void run() {
            setting.set(value);
        }
    }

    // ---- the settings --------------------------------------------------------------------------

    private static final Map<String, Setting> settings = new LinkedHashMap<>(); // the map is the only state (guards.py ratchet)

    /** Every setting that can be given a value, in the order the dialog lists them. */
    public static synchronized List<Setting> settings() {
        if (settings.isEmpty()) {
            of("projection", "Projection", "Projection", PLAIN, "viewSet", "projection");
            of("surface", "Surface", "Projection", PLAIN, "viewSet", "surface_model");
            of("warp", "Warp", "Projection", PLAIN, "viewSet", "warp_lambda");
            of("crop", "Crop", "Projection", RSUN, "viewSet", "crop_rsun");
            of("disk", "Disk", "Projection", FACTOR, "viewSet", "disk_scale");
            of("hdrBrightness", "HDR Brightness", "View, HDR", FACTOR, "displaySet", "hdr_brightness");
            of("hdrMapping", "HDR Mapping", "View, HDR", PLAIN, "displaySet", "hdr_mapping");
            of("hdrKnee", "HDR Knee", "View, HDR", PERCENT, "displaySet", "hdr_knee");
            of("hdrInRange", "HDR In Range", "HDR", PERCENT, "displaySet", "hdr_in_range");
            layer("opacity", "Opacity", PERCENT, range(0, 1), (d, v) -> d.setOpacity(v));
            layer("blend", "Blend", PERCENT, range(0, 1), (d, v) -> d.setBlend(v));
            layer("sharpen", "Sharpen", PERCENT, range(-1, 1), (d, v) -> d.setSharpen(v));
            channel("red", "Red Channel", (d, on) -> d.setColor(on, unit(d.getGreen()), unit(d.getBlue())));
            channel("green", "Green Channel", (d, on) -> d.setColor(unit(d.getRed()), on, unit(d.getBlue())));
            channel("blue", "Blue Channel", (d, on) -> d.setColor(unit(d.getRed()), unit(d.getGreen()), on));
            fits("fitsClipping", "FITS Clipping", names(ImageProcessingSettings.ClippingMode.values()), (p, v) -> p.setClippingMode(named(ImageProcessingSettings.ClippingMode.values(), v)));
            fits("fitsScaling", "FITS Scaling", names(ImageProcessingSettings.ScalingMode.values()), (p, v) -> p.setScalingMode(named(ImageProcessingSettings.ScalingMode.values(), v)));
            fits("fitsGamma", "FITS Gamma", range(ImageProcessingSettings.GAMMA_MIN, ImageProcessingSettings.GAMMA_MAX), (p, v) -> p.setGamma(((Number) v).doubleValue()));
            of("playbackSpeed", "Playback Speed", "Playback and Recording", PLAIN, "playbackSet", "speed");
            of("recordFormat", "Recording Format", "Playback and Recording", PLAIN, "recordingSet", "format");
            of("recordColour", "Recording Colour Sampling", "Playback and Recording", PLAIN, "recordingSet", "chroma");
            of("recordDepth", "Recording Bit Depth", "Playback and Recording", PLAIN, "recordingSet", "depth");
            of("recordLongSide", "Recording Long Side", "Playback and Recording", PIXELS, "recordingSet", "long_side");
            of("recordAspect", "Recording Aspect", "Playback and Recording", PLAIN, "recordingSet", "aspect");
            of("annotationShape", "Annotation Shape", "Annotation", PLAIN, "annotationSet", "mode");
            of("annotationThickness", "Annotation Thickness", "Annotation", PLAIN, "annotationSet", "thickness");
        }
        return List.copyOf(settings.values());
    }

    @Nullable
    public static Setting setting(String id) {
        return settings().stream().filter(s -> s.id.equals(id)).findFirst().orElse(null);
    }

    private static void of(String id, String title, String where, Unit unit, String command, String argument) {
        JSONObject schema = CommandRegistry.get(command).input().getJSONObject("properties").getJSONObject(argument);
        settings.put(id, new Setting(id, title, where, unit, command, argument, schema, null));
    }

    private static void onLayer(String id, String title, Unit unit, JSONObject schema, BiConsumer<ImageLayer, Object> set) {
        settings.put(id, new Setting(id, title, "Image Layers, the active layer", unit, "", "", schema, set));
    }

    private static void layer(String id, String title, Unit unit, JSONObject schema, BiConsumer<ImageDisplaySettings, Double> set) {
        onLayer(id, title, unit, schema, (l, v) -> set.accept(l.getDisplaySettings(), ((Number) v).doubleValue()));
    }

    private static void channel(String id, String title, BiConsumer<ImageDisplaySettings, Float> set) {
        onLayer(id, title, PLAIN, new JSONObject().put("type", "boolean"), (l, v) -> set.accept(l.getDisplaySettings(), unit((Boolean) v)));
    }

    private static void fits(String id, String title, JSONObject schema, BiConsumer<ImageProcessingSettings, Object> set) {
        onLayer(id, title, PLAIN, schema, (l, v) -> set.accept(l.getProcessingSettings(), v));
    }

    private static float unit(boolean on) {
        return on ? 1 : 0;
    }

    private static JSONObject range(double min, double max) {
        return new JSONObject().put("type", "number").put("minimum", min).put("maximum", max);
    }

    private static JSONObject names(Enum<?>[] values) {
        return new JSONObject().put("type", "string").put("enum", new JSONArray(Arrays.stream(values).map(v -> v.name().toLowerCase(Locale.ROOT)).toList()));
    }

    private static <E extends Enum<E>> E named(E[] values, Object name) {
        return Arrays.stream(values).filter(v -> v.name().equalsIgnoreCase(name.toString())).findFirst().orElseThrow();
    }

    // ---- the person's entries ------------------------------------------------------------------

    /** The entry with this id, or null when it names no setting or no value of it. */
    @Nullable
    static Entry parse(String id) {
        int dot = id.indexOf('.', ID.length());
        if (!id.startsWith(ID) || dot < 0 || !(setting(id.substring(ID.length(), dot)) instanceof Setting s))
            return null;
        try {
            String value = id.substring(dot + 1);
            return s.value(value).equals(value) ? new Entry(id, s, value) : null;
        } catch (IllegalArgumentException e) { // a value of another version
            return null;
        }
    }

    /** What the person has made, by setting and value. */
    public static List<Entry> entries() {
        List<Entry> out = new ArrayList<>();
        for (String key : new TreeSet<>(Settings.own().keySet()))
            if (key.startsWith(KeyBindings.PREFIX + ID) && !Settings.getProperty(key).isBlank() && parse(key.substring(KeyBindings.PREFIX.length())) instanceof Entry e) // pref: keys.
                out.add(e);
        return out;
    }

    /** Make an entry for {@code text} as the value of {@code setting}, with no key yet; one that is there stays as it is. Throws with the reason when it is no value of it. */
    public static Entry add(Setting setting, String text) {
        String value = setting.value(text);
        String id = ID + setting.id + "." + value;
        if (!KeyBindings.isCustom(id))
            Settings.setProperty(KeyBindings.PREFIX + id, KeyBindings.NONE);
        return new Entry(id, setting, value);
    }

    /** Take an entry out, and its key with it. */
    public static void remove(String id) {
        if (id.startsWith(ID))
            Settings.setProperty(KeyBindings.PREFIX + id, "");
    }

    private static String plain(double v) {
        return v == Math.rint(v) && Math.abs(v) < 1e9 ? Long.toString((long) v) : java.math.BigDecimal.valueOf(Math.rint(v * 1e6) / 1e6).stripTrailingZeros().toPlainString();
    }

    private SetValues() {}
}
