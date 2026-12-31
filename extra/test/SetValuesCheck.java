package org.helioviewer.jhv.gui.registry;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import javax.swing.KeyStroke;

import org.helioviewer.jhv.app.GlobalPreferences;
import org.helioviewer.jhv.app.Settings;
import org.helioviewer.jhv.display.HdrGain;
import org.helioviewer.jhv.gui.DesktopIntegration;
import org.helioviewer.jhv.layers.ImageLayer;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * "Set Blend to 50%" as a key (gui/registry/SetValues.java): what may be typed, what is kept, that each
 * setting really lands on the value, and that two keys cannot be the same. Runs in a throwaway home;
 * needs a display, as KeyBindingsCheck. The key press itself is in InterfaceModeCheck.
 */
public final class SetValuesCheck {

    private static final String FIXTURE = "extra/test/data/mrzqs260301t2314c2308_169.fits"; // as InterfaceModeCheck

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static String refused(String setting, String text) {
        try {
            return SetValues.setting(setting).value(text).isEmpty() ? "" : null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    private static boolean lands(String id, String value, Supplier<Object> now, Object want) {
        SetValues.add(SetValues.setting(id), value).run();
        Object got = now.get();
        boolean ok = want instanceof Number w && got instanceof Number g ? Math.abs(w.doubleValue() - g.doubleValue()) < 1e-6 : want.equals(got);
        if (!ok)
            System.out.println("       " + id + " " + value + " gave " + got);
        return ok;
    }

    private static Object get(String command, String key) {
        Dispatch.Result r = Dispatch.invoke(command, new JSONObject());
        return r.value() == null ? r.message() : r.value().opt(key);
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("user.home", Files.createTempDirectory("hfs-set-values").toString()); // before Settings or Directories load
        org.helioviewer.jhv.app.Platform.init();
        org.helioviewer.jhv.io.Directories.createPersistentDirs();
        org.helioviewer.jhv.io.Directories.createCacheDirs();
        org.helioviewer.jhv.io.DataSources.initSources(); // as HFStudio.main: before the settings
        Settings.load();
        org.helioviewer.jhv.app.AppInit.loadSpice();
        java.awt.EventQueue.invokeAndWait(SetValuesCheck::run);
        System.out.println(failures == 0 ? "SetValuesCheck: all ok" : "SetValuesCheck: " + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void run() {
        org.helioviewer.jhv.gui.UIGlobals.setLaf();
        // What may be typed
        SetValues.Setting blend = SetValues.setting("blend");
        expect("a percentage, with or without its sign", blend.value("50").equals("50") && blend.value(" 50 %").equals("50") && blend.value("12.50%").equals("12.5"));
        expect("beyond its range it is refused, and says the range: " + refused("blend", "150"), refused("blend", "150") != null && refused("blend", "150").contains("from 0 to 100"));
        expect("so is no number: " + refused("blend", "half"), refused("blend", "half") != null && refused("blend", "NaN") != null && refused("blend", "") != null);
        expect("a word where the setting has one: " + SetValues.setting("crop").hint(), SetValues.setting("crop").value("Auto").equals("auto") && refused("crop", "1") != null && SetValues.setting("crop").value("30").equals("30"));
        expect("a choice only from the list", SetValues.setting("projection").value("HELIORADIAL").equals("helioradial") && refused("projection", "sideways") != null);
        expect("a whole number where the setting is one", refused("recordLongSide", "1920.5") != null && SetValues.setting("recordLongSide").value("1920 px").equals("1920"));
        List<String> mute = SetValues.settings().stream().filter(s -> s.choices().isEmpty() && s.hint().isEmpty()).map(s -> s.id).toList();
        expect("every setting offers its choices or says what to type (" + SetValues.settings().size() + ") " + mute, mute.isEmpty());

        // What is kept
        int menu = DesktopIntegration.menuShortcutMask;
        SetValues.Entry half = SetValues.add(blend, "50%");
        SetValues.Entry full = SetValues.add(blend, "100");
        expect("one setting can have several: " + half.title() + ", " + full.title(), half.title().equals("Set Blend to 50%") && SetValues.entries().equals(List.of(full, half)));
        expect("each starts with no key", KeyBindings.currentBinding(half.id()) == null && "none".equals(Settings.getProperty("keys.set.blend.50")));
        KeyStroke key = KeyStroke.getKeyStroke(KeyEvent.VK_5, menu | InputEvent.ALT_DOWN_MASK);
        expect("a key is kept as any other is", KeyBindings.set(half.id(), key) == null && key.equals(KeyBindings.current(half.id())) && "menu alt 5".equals(Settings.getProperty("keys.set.blend.50")));
        expect("made again, it keeps its key", SetValues.add(blend, "50").equals(half) && key.equals(KeyBindings.current(half.id())));
        expect("a second entry cannot take it: " + KeyBindings.set(full.id(), key), KeyBindings.set(full.id(), key) != null && KeyBindings.current(full.id()) == null);
        expect("nor can a command: " + KeyBindings.set("sendToPython", key), KeyBindings.set("sendToPython", key) != null);
        expect("nor an entry a command's: " + KeyBindings.set(full.id(), KeyBindings.current("zoomIn")), KeyBindings.set(full.id(), KeyBindings.current("zoomIn")) != null);
        expect("the shortcuts overlay lists it", ShortcutIndex.build().stream().anyMatch(r -> r.name().equals("Set Blend to 50%")) && ShortcutIndex.build().stream().noneMatch(r -> r.name().equals("Set Blend to 100%")));
        expect("Global Preferences carries it", GlobalPreferences.classify("keys.set.blend.50", "menu alt 5") == GlobalPreferences.Kind.SETTING);
        Settings.setProperty("keys.set.blend.500", "none"); // another version's, or a slip in the file
        Settings.setProperty("keys.set.noSuch.1", "none");
        expect("what it cannot read is left out", SetValues.entries().size() == 2 && KeyBindings.set("set.noSuch.1", key) != null);
        KeyBindings.reset(half.id());
        expect("Reset takes the key and leaves the entry", SetValues.entries().contains(half) && KeyBindings.current(half.id()) == null);
        SetValues.remove(full.id());
        expect("Remove takes the entry", SetValues.entries().equals(List.of(half)));
        KeyBindings.resetAll();
        expect("Reset All takes them all", SetValues.entries().isEmpty());

        // Each lands on its value, through the command a script would use
        List<String> tried = new ArrayList<>();
        Map<String, Boolean> ok = new java.util.LinkedHashMap<>();
        ok.put("projection", lands("projection", "helioradial", () -> get("viewGet", "projection"), "helioradial"));
        ok.put("surface", lands("surface", "CelestialSphere", () -> get("viewGet", "surface_model"), "CelestialSphere"));
        ok.put("warp", lands("warp", "-0.5", () -> get("viewGet", "warp_lambda"), -0.5));
        ok.put("crop", lands("crop", "12.5", () -> get("viewGet", "crop_rsun"), 12.5) && lands("crop", "auto", () -> get("viewGet", "crop_rsun"), "auto"));
        ok.put("disk", lands("disk", "0.8", () -> get("viewGet", "disk_scale"), 0.8));
        ok.put("hdrBrightness", lands("hdrBrightness", "2", () -> Double.valueOf(HdrGain.setting()), 2) && org.helioviewer.jhv.gui.SettingCommands.choices("nextHdrBrightness").stream().filter(c -> c.on().getAsBoolean()).count() == 1 && lands("hdrBrightness", "auto", HdrGain::setting, "auto"));
        String mapping = SetValues.setting("hdrMapping").choices().getLast();
        ok.put("hdrMapping", lands("hdrMapping", mapping, () -> HdrGain.mode() == HdrGain.Mode.values()[HdrGain.Mode.values().length - 1], true));
        ok.put("hdrKnee", lands("hdrKnee", "60", HdrGain::knee, 0.6));
        ok.put("hdrInRange", lands("hdrInRange", "7", HdrGain::inRange, 0.07));
        ok.put("playbackSpeed", lands("playbackSpeed", "13", () -> get("playbackGet", "speed"), 13));
        for (String[] r : new String[][]{{"recordFormat", "format"}, {"recordAspect", "aspect"}}) {
            boolean all = true;
            for (String c : SetValues.setting(r[0]).choices())
                all &= lands(r[0], c, () -> String.valueOf(get("recordingGet", r[1])), c);
            ok.put(r[0], all);
        }
        // Not every format carries every colour sampling and depth: refused there, and each reachable in some format
        for (String[] r : new String[][]{{"recordColour", "chroma"}, {"recordDepth", "depth"}}) {
            java.util.Set<String> left = new java.util.TreeSet<>(SetValues.setting(r[0]).choices());
            for (String format : SetValues.setting("recordFormat").choices())
                for (String colour : SetValues.setting("recordColour").choices())
                    for (String c : List.copyOf(left)) {
                        SetValues.add(SetValues.setting("recordFormat"), format).run();
                        SetValues.add(SetValues.setting("recordColour"), colour).run();
                        SetValues.add(SetValues.setting(r[0]), c).run();
                        if (c.equals(get("recordingGet", r[1])))
                            left.remove(c);
                    }
            ok.put(r[0], left.isEmpty());
        }
        ok.put("recordLongSide", lands("recordLongSide", "1920", () -> get("recordingGet", "long_side"), 1920));
        ok.put("annotationShape", lands("annotationShape", SetValues.setting("annotationShape").choices().getLast(), () -> org.helioviewer.jhv.app.state.ViewState.modeData().annotationMode().name().toLowerCase(java.util.Locale.ROOT), SetValues.setting("annotationShape").choices().getLast()));
        ok.put("annotationThickness", lands("annotationThickness", "7", org.helioviewer.jhv.annotation.Annotations::getThicknessValue, 7));

        ImageLayer layer = ImageLayer.createDetached(new JSONObject().put("uris", new JSONArray().put(new File(FIXTURE).getAbsoluteFile().toURI().toString())));
        var d = layer.getDisplaySettings();
        var p = layer.getProcessingSettings();
        SetValues.setting("opacity").put(layer, "40");
        SetValues.setting("blend").put(layer, "50");
        SetValues.setting("sharpen").put(layer, "-25");
        SetValues.setting("green").put(layer, "off");
        SetValues.setting("fitsClipping").put(layer, "percentile05");
        SetValues.setting("fitsScaling").put(layer, "beta");
        SetValues.setting("fitsGamma").put(layer, "0.4");
        ok.put("opacity", Math.abs(d.getOpacity() - 0.4) < 1e-6);
        ok.put("blend", Math.abs(d.getBlend() - 0.5) < 1e-6);
        ok.put("sharpen", Math.abs(d.getSharpen() + 0.25) < 1e-6);
        ok.put("green", !d.getGreen());
        ok.put("red", d.getRed()); // each leaves the other two alone
        ok.put("blue", d.getBlue());
        SetValues.setting("red").put(layer, "off");
        SetValues.setting("green").put(layer, "on");
        ok.merge("green", !d.getRed() && d.getGreen() && d.getBlue(), Boolean::logicalAnd);
        ok.put("fitsClipping", p.fitsParameters().clippingMode().name().equals("Percentile05"));
        ok.put("fitsScaling", p.fitsParameters().scalingMode().name().equals("Beta"));
        ok.put("fitsGamma", Math.abs(p.fitsParameters().gamma() - 0.4) < 1e-6);
        ok.forEach((id, good) -> {
            if (!good)
                tried.add(id);
        });
        expect("each setting lands on its value " + tried, tried.isEmpty());
        List<String> untried = SetValues.settings().stream().map(s -> s.id).filter(id -> !ok.containsKey(id)).toList();
        expect("and none was left untried " + untried, untried.isEmpty());
        SetValues.add(blend, "50").run(); // says so on the picture
        expect("with no layer loaded, a layer's setting is only a message", blend.isLayers() && org.helioviewer.jhv.layers.Layers.getActiveImageLayer().getDisplaySettings().getBlend() == 1);
    }
}
