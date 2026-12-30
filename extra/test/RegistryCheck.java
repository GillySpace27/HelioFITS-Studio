package org.helioviewer.jhv.gui.registry;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.helioviewer.jhv.gui.ActionCatalog;

import org.json.JSONObject;

/**
 * The command registry: every catalogued action is a command, a call is checked against its schema
 * before it runs, Dispatch answers rather than throws, the controls file resolves, and
 * docs/commands.json (the registry as an MCP tools list) is current; and the data commands refuse
 * what they cannot do in words. Building the catalog needs a display; run-checks.sh reruns this with one.
 */
public final class RegistryCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    private static JSONObject o(String json) {
        return new JSONObject(json);
    }

    public static void main(String[] args) throws Exception {
        // Schema, on made-up schemas
        JSONObject s = o("{\"type\":\"object\",\"properties\":{\"n\":{\"type\":\"integer\",\"minimum\":0,\"maximum\":9},"
                + "\"axis\":{\"type\":\"string\",\"enum\":[\"X\",\"Y\"]},\"f\":{\"type\":\"number\"},\"b\":{\"type\":\"boolean\"}},"
                + "\"required\":[\"n\"],\"additionalProperties\":false}");
        expect("schema: a good call has no problems", Schema.validate(s, o("{\"n\":3,\"axis\":\"X\",\"f\":1.5,\"b\":true}")).isEmpty());
        expect("schema: a missing required argument is named", Schema.validate(s, o("{}")).toString().contains("'n'"));
        expect("schema: a string where an integer belongs", !Schema.validate(s, o("{\"n\":\"3\"}")).isEmpty());
        expect("schema: a fraction where an integer belongs", !Schema.validate(s, o("{\"n\":3.5}")).isEmpty());
        expect("schema: below the minimum", !Schema.validate(s, o("{\"n\":-1}")).isEmpty());
        expect("schema: above the maximum", !Schema.validate(s, o("{\"n\":10}")).isEmpty());
        expect("schema: outside the enum", !Schema.validate(s, o("{\"n\":1,\"axis\":\"Z\"}")).isEmpty());
        expect("schema: an unknown argument when additionalProperties is false", !Schema.validate(s, o("{\"n\":1,\"zz\":1}")).isEmpty());
        expect("schema: grammar of the type message: " + Schema.validate(s, o("{\"n\":\"3\"}")), Schema.validate(s, o("{\"n\":\"3\"}")).toString().contains("an integer"));
        expect("schema: a bad boolean", !Schema.validate(s, o("{\"n\":1,\"b\":\"yes\"}")).isEmpty());
        JSONObject so = o("{\"type\":\"object\",\"properties\":{\"p\":{\"type\":\"object\"}},\"additionalProperties\":false}");
        expect("schema: an object argument is accepted", Schema.validate(so, o("{\"p\":{\"gamma\":0.5}}")).isEmpty());
        expect("schema: a string where an object belongs: " + Schema.validate(so, o("{\"p\":\"x\"}")),
                Schema.validate(so, o("{\"p\":\"x\"}")).toString().contains("an object"));
        JSONObject sa = o("{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"array\",\"minItems\":1,\"maxItems\":2},"
                + "\"v\":{\"type\":\"number\",\"exclusiveMinimum\":0}},\"additionalProperties\":false}");
        expect("schema: an array argument is accepted: " + Schema.validate(sa, o("{\"a\":[\"x\"]}")), Schema.validate(sa, o("{\"a\":[\"x\"]}")).isEmpty());
        expect("schema: a string where an array belongs", Schema.validate(sa, o("{\"a\":\"x\"}")).toString().contains("an array"));
        expect("schema: fewer items than minItems", !Schema.validate(sa, o("{\"a\":[]}")).isEmpty());
        expect("schema: more items than maxItems", !Schema.validate(sa, o("{\"a\":[1,2,3]}")).isEmpty());
        expect("schema: exclusiveMinimum refuses the bound itself", !Schema.validate(sa, o("{\"v\":0}")).isEmpty());
        expect("schema: exclusiveMinimum takes a value above it", Schema.validate(sa, o("{\"v\":0.1}")).isEmpty());

        // The real registry (a display is needed from here). The data commands reach Layers, whose
        // null image layer reaches SPICE, so the native is loaded first; in a throwaway home, since
        // the cache folders it wants and anything a view change writes must not land in the real one.
        System.setProperty("user.home", Files.createTempDirectory("hfs-registry").toString());
        org.helioviewer.jhv.app.Platform.init();
        org.helioviewer.jhv.io.Directories.createPersistentDirs(); // SPICE and Settings write there; Windows does not make parents for them
        org.helioviewer.jhv.io.Directories.createCacheDirs();
        org.helioviewer.jhv.app.AppInit.loadSpice();
        Set<String> actionIds = new LinkedHashSet<>();
        for (ActionCatalog.Entry e : ActionCatalog.all())
            actionIds.add(e.id());
        Set<String> commandIds = new LinkedHashSet<>();
        for (CommandSpec c : CommandRegistry.all())
            commandIds.add(c.id());
        expect("every catalogued action is a command, missing " + diff(actionIds, commandIds), commandIds.containsAll(actionIds));
        Set<String> blank = new LinkedHashSet<>();
        for (CommandSpec c : CommandRegistry.all())
            if (c.description().isBlank() || c.input() == null || c.output() == null)
                blank.add(c.id());
        expect("every command has a description and both schemas, without " + blank, blank.isEmpty());
        Set<String> classified = new LinkedHashSet<>(CommandRegistry.EFFECTS.keySet());
        classified.addAll(CommandRegistry.UI_ONLY);
        Set<String> unclassified = new LinkedHashSet<>(actionIds);
        unclassified.removeAll(classified);
        expect("every catalogued action has an effect (add it to EFFECTS or UI_ONLY), missing " + unclassified, unclassified.isEmpty());
        expect("no id is in both EFFECTS and UI_ONLY", java.util.Collections.disjoint(CommandRegistry.EFFECTS.keySet(), CommandRegistry.UI_ONLY));
        Set<String> unknownEffects = new LinkedHashSet<>(classified);
        unknownEffects.removeAll(actionIds);
        expect("every id in the effect tables is a catalogued action, stale " + unknownEffects, unknownEffects.isEmpty());

        // Dispatch
        expect("dispatch: an unknown id", "unknown-command".equals(Dispatch.invoke("noSuchCommand", null).error()));
        Dispatch.Result missing = Dispatch.invoke("seekFrame", o("{}"));
        expect("dispatch: a missing argument is refused before the handler: " + missing.message(), "invalid-arguments".equals(missing.error()));
        expect("dispatch: a negative frame is refused", "invalid-arguments".equals(Dispatch.invoke("seekFrame", o("{\"frame\":-2}")).error()));
        expect("dispatch: an unknown argument is refused", "invalid-arguments".equals(Dispatch.invoke("playPause", o("{\"x\":1}")).error()));
        expect("dispatch: a bad axis is refused", "invalid-arguments".equals(Dispatch.invoke("rotateView90", o("{\"axis\":\"Q\"}")).error()));
        Dispatch.Result badTime = Dispatch.invoke("seekTime", o("{\"time\":\"not a time\"}"));
        expect("dispatch: an unparsable time is invalid-arguments, not a throw: " + badTime.error() + " " + badTime.message(),
                "invalid-arguments".equals(badTime.error()));
        Dispatch.Result ok = Dispatch.invoke("describeControl", o("{\"id\":\"searchControls\"}"));
        expect("dispatch: a good call runs and returns its result: " + ok.error() + " " + ok.value(),
                ok.ok() && ok.value().optString("title").equals("Search Controls") && !ok.value().optString("shortcut").isEmpty());
        expect("dispatch: describeControl on an unknown id is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("describeControl", o("{\"id\":\"nope\"}")).error()));
        Dispatch.Result listed = Dispatch.invoke("listCommands", null);
        expect("dispatch: listCommands returns every command: " + listed.value().optJSONArray("commands"),
                listed.ok() && listed.value().getJSONArray("commands").length() == CommandRegistry.all().size());
        String disabled = null;
        for (ActionCatalog.Entry e : ActionCatalog.all())
            if (!e.action().isEnabled() && disabled == null)
                disabled = e.id();
        if (disabled == null)
            System.out.println("  note  no catalogued action is disabled at start, so the disabled answer is not exercised");
        else
            expect("dispatch: a disabled action answers disabled (" + disabled + ")", "disabled".equals(Dispatch.invoke(disabled, null).error()));

        // The data commands (DataCommands): registered with the effects a front end confirms on
        Map<String, CommandSpec.Effect> data = new java.util.LinkedHashMap<>();
        data.put("layerAdd", CommandSpec.Effect.WRITE);
        data.put("layerList", CommandSpec.Effect.READ);
        data.put("layerRemove", CommandSpec.Effect.DESTRUCTIVE);
        data.put("layerReload", CommandSpec.Effect.WRITE);
        data.put("filterSet", CommandSpec.Effect.WRITE);
        data.put("viewSet", CommandSpec.Effect.WRITE);
        data.put("viewGet", CommandSpec.Effect.READ);
        data.put("frameGet", CommandSpec.Effect.READ);
        data.put("previewRender", CommandSpec.Effect.READ);
        data.put("exportStill", CommandSpec.Effect.WRITE);
        data.put("exportMovie", CommandSpec.Effect.WRITE);
        data.put("layerAddPunch", CommandSpec.Effect.WRITE);
        data.put("layerOpenFiles", CommandSpec.Effect.WRITE);
        data.put("cmeList", CommandSpec.Effect.READ);
        data.put("cmeTrack", CommandSpec.Effect.WRITE);
        data.put("cmeFronts", CommandSpec.Effect.WRITE);
        data.put("cmeMeasure", CommandSpec.Effect.WRITE);
        data.put("animate", CommandSpec.Effect.WRITE);
        data.put("cometList", CommandSpec.Effect.READ);
        data.put("cometTrack", CommandSpec.Effect.WRITE);
        data.put("trackStop", CommandSpec.Effect.WRITE);
        data.put("trackGet", CommandSpec.Effect.READ);
        Set<String> wrong = new LinkedHashSet<>();
        for (Map.Entry<String, CommandSpec.Effect> e : data.entrySet()) {
            CommandSpec c = CommandRegistry.get(e.getKey());
            if (c == null || c.effect() != e.getValue())
                wrong.add(e.getKey());
        }
        expect("every data command is registered with its effect, wrong " + wrong, wrong.isEmpty());
        Dispatch.Result noLayers = Dispatch.invoke("layerList", null);
        expect("dispatch: layerList with no layers answers an empty list: " + noLayers.message() + " " + noLayers.value(),
                noLayers.ok() && noLayers.value().getJSONArray("layers").isEmpty());
        expect("dispatch: layerRemove on an unknown id is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("layerRemove", o("{\"layer_id\":99}")).error()));
        expect("dispatch: frameGet on an unknown id is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("frameGet", o("{\"layer_id\":99}")).error()));
        expect("dispatch: filterSet with an unknown filter is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("filterSet", o("{\"layer_id\":1,\"filter\":\"blur\"}")).error()));
        expect("dispatch: filterSet with a chain over the cap is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("filterSet",
                o("{\"layer_id\":1,\"filter\":\"rhef\",\"chain\":[{\"filter\":\"mgn\"},{\"filter\":\"wow\"},{\"filter\":\"mgn\"}]}")).error()));
        Dispatch.Result goodChain = Dispatch.invoke("filterSet", o("{\"layer_id\":99,\"filter\":\"rhef\",\"chain\":[{\"filter\":\"mgn\",\"strength\":0.5}]}"));
        expect("dispatch: filterSet with a good chain passes the schema and reaches the layer lookup: " + goodChain.message(),
                "invalid-arguments".equals(goodChain.error()) && goodChain.message().contains("no layer with id 99"));
        expect("dispatch: filterSet with a chain stage of none is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("filterSet",
                o("{\"layer_id\":1,\"filter\":\"rhef\",\"chain\":[{\"filter\":\"none\"}]}")).error()));
        expect("dispatch: filterSet with a chain strength above 1 is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("filterSet",
                o("{\"layer_id\":1,\"filter\":\"rhef\",\"chain\":[{\"filter\":\"mgn\",\"strength\":1.5}]}")).error()));
        // The Projection palette's Crop as viewSet crop_rsun: a radius above 1 or auto, read back by viewGet
        expect("dispatch: viewSet crop_rsun 1 is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("viewSet", o("{\"crop_rsun\":1}")).error()));
        expect("dispatch: viewSet crop_rsun \"wide\" is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("viewSet", o("{\"crop_rsun\":\"wide\"}")).error()));
        Dispatch.Result crop = Dispatch.invoke("viewSet", o("{\"crop_rsun\":6.5}"));
        Object cropRead = Dispatch.invoke("viewGet", null).value().opt("crop_rsun");
        expect("dispatch: viewSet crop_rsun 6.5 is read back by viewGet: " + crop.message() + " " + cropRead,
                crop.ok() && cropRead instanceof Number n && n.doubleValue() == 6.5);
        Dispatch.invoke("viewSet", o("{\"crop_rsun\":\"auto\"}"));
        expect("dispatch: viewSet crop_rsun auto is read back as auto", "auto".equals(Dispatch.invoke("viewGet", null).value().opt("crop_rsun")));
        // The Playback and Recording pane's choices: swing read back, an unknown output refused, no recording to stop
        Dispatch.Result swing = Dispatch.invoke("playbackSet", o("{\"advance_mode\":\"swing\",\"speed\":12,\"speed_unit\":\"frames_per_second\"}"));
        JSONObject playback = Dispatch.invoke("playbackGet", null).value();
        expect("dispatch: playbackSet swing at 12 fps is read back by playbackGet: " + swing.message() + " " + playback,
                swing.ok() && "swing".equals(playback.opt("advance_mode")) && playback.optInt("speed") == 12);
        Dispatch.invoke("playbackSet", o("{\"advance_mode\":\"loop\"}"));
        expect("dispatch: exportMovie output bounce is invalid-arguments",
                "invalid-arguments".equals(Dispatch.invoke("exportMovie", o("{\"path\":\"/tmp/x.mp4\",\"output\":\"bounce\"}")).error()));
        expect("dispatch: recordStop with nothing recording is refused", !Dispatch.invoke("recordStop", null).ok());
        expect("dispatch: layerAdd without its arguments is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("layerAdd", o("{\"source\":\"jp2\"}")).error()));
        expect("dispatch: layerAdd from an unknown source is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("layerAdd",
                o("{\"source\":\"tape\",\"dataset\":\"x\",\"start\":\"2024-01-01T00:00\",\"end\":\"2024-01-01T01:00\"}")).error()));
        // The Track CME and Track Comet palettes, as commands (TrackCommands), and the PUNCH and local-file sources
        Dispatch.Result noMovie = Dispatch.invoke("cmeTrack", o("{\"onset\":\"2025-09-21T20:00\"}"));
        expect("dispatch: cmeTrack with no movie loaded is invalid-arguments in words: " + noMovie.message(),
                "invalid-arguments".equals(noMovie.error()) && noMovie.message().contains("load a coronagraph movie"));
        expect("dispatch: cmeList with no movie loaded is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("cmeList", null).error()));
        expect("dispatch: cometList with no movie loaded is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("cometList", null).error()));
        expect("dispatch: cmeTrack without an onset is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("cmeTrack", o("{}")).error()));
        expect("dispatch: cmeTrack with an unparsable onset is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("cmeTrack", o("{\"onset\":\"soon\"}")).error()));
        Dispatch.Result half = Dispatch.invoke("cmeTrack", o("{\"onset\":\"2025-09-21T20:00\",\"speed_km_s\":600}"));
        expect("dispatch: cmeTrack with a speed but no position angle is invalid-arguments: " + half.message(),
                "invalid-arguments".equals(half.error()) && half.message().contains("with speed_km_s"));
        expect("dispatch: cmeTrack with a speed of 0 is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("cmeTrack",
                o("{\"onset\":\"2025-09-21T20:00\",\"speed_km_s\":0,\"position_angle_deg\":225}")).error()));
        expect("dispatch: cmeTrack with an unknown mode is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("cmeTrack",
                o("{\"onset\":\"2025-09-21T20:00\",\"mode\":\"spin\"}")).error()));
        expect("dispatch: cometTrack without a designation is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("cometTrack", o("{}")).error()));
        Dispatch.Result idle = Dispatch.invoke("trackGet", null);
        expect("dispatch: trackGet with nothing tracked answers tracking false: " + idle.value(), idle.ok() && !idle.value().getBoolean("tracking"));
        Dispatch.Result stopped = Dispatch.invoke("trackStop", o("{\"restore\":true}"));
        expect("dispatch: trackStop with nothing tracked is harmless: " + stopped.error(), stopped.ok() && !stopped.value().getBoolean("tracking"));
        expect("dispatch: layerOpenFiles with no paths is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("layerOpenFiles", o("{\"paths\":[]}")).error()));
        Dispatch.Result nofile = Dispatch.invoke("layerOpenFiles", o("{\"paths\":[\"/no/such/file.fits\"]}"));
        expect("dispatch: layerOpenFiles on a missing file is invalid-arguments naming it: " + nofile.message(),
                "invalid-arguments".equals(nofile.error()) && nofile.message().replace('\\', '/').contains("/no/such/file.fits")); // Windows names it with backslashes
        // A file of several images: the API names the image or is refused at once with the choices, never the dialog.
        java.io.File cube = java.nio.file.Files.createTempDirectory("registrycube").resolve("cube.fits").toFile();
        nom.tam.fits.ImageHDU hdu = (nom.tam.fits.ImageHDU) nom.tam.fits.Fits.makeHDU(new float[2][3][4]);
        hdu.getHeader().addValue("OBSLAYR1", "Polar_tB", "layer");
        hdu.getHeader().addValue("OBSLAYR2", "Polar_pB", "layer");
        try (nom.tam.fits.Fits fits = new nom.tam.fits.Fits(); nom.tam.util.FitsOutputStream out = new nom.tam.util.FitsOutputStream(Files.newOutputStream(cube.toPath()))) {
            fits.addHDU(hdu);
            fits.write(out);
        }
        Dispatch.Result several = Dispatch.invoke("layerOpenFiles", o("{\"paths\":[\"" + cube.toString().replace('\\', '/') + "\"]}"));
        expect("dispatch: layerOpenFiles on a multi-image file without image is invalid-arguments listing the choices: " + several.message(),
                "invalid-arguments".equals(several.error()) && several.message().contains("1. Polar_tB") && several.message().contains("2. Polar_pB"));
        Dispatch.Result nomatch = Dispatch.invoke("layerOpenFiles", o("{\"paths\":[\"" + cube.toString().replace('\\', '/') + "\"],\"image\":\"nope\"}"));
        expect("dispatch: layerOpenFiles with an image that matches nothing is invalid-arguments listing the choices: " + nomatch.message(),
                "invalid-arguments".equals(nomatch.error()) && nomatch.message().contains("'nope'") && nomatch.message().contains("2. Polar_pB"));
        expect("dispatch: layerAddPunch at an unknown level is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("layerAddPunch",
                o("{\"level\":\"9\",\"product\":\"PAM\",\"start\":\"2025-09-21T20:00\",\"end\":\"2025-09-22T20:00\"}")).error()));
        expect("dispatch: layerAddPunch with end before start is invalid-arguments", "invalid-arguments".equals(Dispatch.invoke("layerAddPunch",
                o("{\"level\":\"3\",\"product\":\"PAM\",\"start\":\"2025-09-22T20:00\",\"end\":\"2025-09-21T20:00\"}")).error()));
        Dispatch.Result view = Dispatch.invoke("viewGet", null);
        expect("dispatch: viewGet answers the projection and lambda: " + view.message() + " " + view.value(),
                view.ok() && !view.value().optString("projection").isEmpty() && view.value().has("warp_lambda") && view.value().has("zoom"));
        String before = view.ok() ? view.value().getString("projection") : "orthographic";
        Dispatch.Result set = Dispatch.invoke("viewSet", o("{\"projection\":\"hpc\",\"warp_lambda\":0.5}"));
        Dispatch.Result after = Dispatch.invoke("viewGet", null);
        expect("dispatch: viewSet changes what viewGet reads: " + set.error() + " " + after.value(),
                set.ok() && after.ok() && after.value().getString("projection").equals("hpc") && after.value().getDouble("warp_lambda") == 0.5);
        Dispatch.invoke("viewSet", o("{\"projection\":\"" + before + "\"}"));
        expect("dispatch: viewSet refuses an unknown projection", "invalid-arguments".equals(Dispatch.invoke("viewSet", o("{\"projection\":\"mercator\"}")).error()));
        expect("dispatch: viewSet refuses a lambda outside [-1, 1]", "invalid-arguments".equals(Dispatch.invoke("viewSet", o("{\"warp_lambda\":2}")).error()));
        Dispatch.Result lanes = Dispatch.invoke("animate", o("{\"tracks\":[{\"param\":\"display.warpOuterRadius\",\"keys\":[{\"time\":\"2025-09-21T20:00\",\"value\":4},"
                + "{\"time\":\"2025-09-21T22:00\",\"value\":10,\"interp\":\"hold\"}]}]}"));
        org.helioviewer.jhv.automation.Automation.apply(new org.helioviewer.jhv.time.JHVTime("2025-09-21T21:00").milli);
        expect("dispatch: animate moves the crop with time, 7 half way from 4 to 10: " + lanes.message() + " " + Dispatch.invoke("viewGet", null).value(),
                lanes.ok() && Math.abs(Dispatch.invoke("viewGet", null).value().optDouble("crop_rsun") - 7) < 1e-9);
        String kept = Dispatch.invoke("animate", o("{}")).value().toString();
        for (String bad : new String[]{"{\"param\":\"nope\",\"keys\":[{\"time\":\"2025-09-21T20:00\",\"value\":4}]}", "{\"param\":\"display.warpOuterRadius\",\"keys\":[]}",
                "{\"param\":\"display.warpOuterRadius\",\"keys\":[{\"time\":\"2025-09-21T20:00\",\"value\":0.5}]}", "{\"param\":\"display.warpLambda\",\"keys\":[{\"time\":\"soon\",\"value\":0}]}",
                "{\"param\":\"display.warpLambda\",\"keys\":[{\"time\":\"2025-09-21T20:00\",\"value\":0,\"interp\":\"bezier\"}]}"}) {
            Dispatch.Result refused = Dispatch.invoke("animate", o("{\"tracks\":[" + bad + "]}"));
            expect("dispatch: animate refuses it and keeps the tracks: " + refused.message(),
                    "invalid-arguments".equals(refused.error()) && kept.equals(Dispatch.invoke("animate", o("{}")).value().toString()));
        }
        expect("dispatch: animate with [] clears them", Dispatch.invoke("animate", o("{\"tracks\":[]}")).value().getJSONArray("tracks").isEmpty());
        Dispatch.invoke("viewSet", o("{\"crop_rsun\":\"auto\"}"));
        for (String bad : new String[]{"{}", "{\"front\":\"nobody\"}", "{\"front\":\"a\",\"onset\":\"2025-09-21T20:00\"}", "{\"onset\":\"2025-09-21T20:00\",\"speed_km_s\":500}"}) {
            Dispatch.Result refused = Dispatch.invoke("cmeMeasure", o(bad));
            expect("dispatch: cmeMeasure with " + bad + " is refused in words: " + refused.message(), "invalid-arguments".equals(refused.error()));
        }
        Dispatch.Result still = Dispatch.invoke("exportStill", o("{\"path\":\"nowhere.png\"}"));
        expect("dispatch: exportStill with nothing loaded fails in words, not a throw: " + still.message(), "failed".equals(still.error()) && still.message().contains("no image layer"));
        expect("dispatch: previewRender refuses a tiny size", "invalid-arguments".equals(Dispatch.invoke("previewRender", o("{\"long_side\":2}")).error()));

        // ControlRegistry
        ControlRegistry.Entry layers = ControlRegistry.get("imageLayersNew");
        expect("controls.json: imageLayersNew is a control with a tooltip", layers != null && layers.kind() == ControlRegistry.Kind.CONTROL && !layers.tooltip().isEmpty());
        expect("a tour that points at a control is listed on it: " + (layers == null ? null : layers.tours()),
                layers != null && layers.tours().contains("getting-started"));
        ControlRegistry.Entry search = ControlRegistry.get("searchControls");
        expect("a command carries its shortcut as text: " + (search == null ? null : search.shortcut()), search != null && !search.shortcut().isEmpty());
        javax.swing.Action zoomAction = ActionCatalog.get("zoomOut").action();
        Object oldKey = zoomAction.getValue(javax.swing.Action.ACCELERATOR_KEY);
        zoomAction.putValue(javax.swing.Action.ACCELERATOR_KEY, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_F8, 0));
        String live = ControlRegistry.get("zoomOut").shortcut();
        zoomAction.putValue(javax.swing.Action.ACCELERATOR_KEY, oldKey);
        expect("the shortcut text follows a change made while running: " + live, live.equals("F8"));
        expect("a command carries its spec", search != null && search.command() != null && search.command().id().equals("searchControls"));
        Set<String> dashes = new LinkedHashSet<>();
        for (ControlRegistry.Entry e : ControlRegistry.all())
            if ((e.title() + e.where() + e.words() + e.tooltip()).indexOf(0x2014) >= 0) // U+2014
                dashes.add(e.id());
        expect("no em dash in a title, place, words or tooltip: " + dashes, dashes.isEmpty());
        int withDoc = 0;
        for (ControlRegistry.Entry e : ControlRegistry.all())
            if (e.doc() != null)
                withDoc++;
        System.out.println("  note  " + withDoc + " of " + ControlRegistry.all().size() + " entries link a doc page (not yet required)");

        // docs/commands.json is the registry
        Path file = Path.of("docs/commands.json");
        if (!Files.exists(file))
            expect("docs/commands.json exists; make it with: java ... org.helioviewer.jhv.gui.registry.CommandRegistry docs/commands.json", false);
        else
            expect("docs/commands.json is current (regenerate with CommandRegistry.main)",
                    CommandRegistry.manifest().similar(new JSONObject(Files.readString(file))));

        System.out.println(failures == 0 ? "RegistryCheck: ok" : "RegistryCheck: " + failures + " FAIL");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static Set<String> diff(Set<String> a, Set<String> b) {
        Set<String> d = new LinkedHashSet<>(a);
        d.removeAll(b);
        return d;
    }
}
