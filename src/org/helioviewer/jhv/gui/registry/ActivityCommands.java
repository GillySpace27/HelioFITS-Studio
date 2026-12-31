package org.helioviewer.jhv.gui.registry;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.helioviewer.jhv.activity.Activity;
import org.helioviewer.jhv.activity.Driver;
import org.helioviewer.jhv.activity.Health;
import org.helioviewer.jhv.activity.HealthRecorder;
import org.helioviewer.jhv.activity.HealthRules;
import org.helioviewer.jhv.activity.MemoryHealth;
import org.helioviewer.jhv.gui.dialog.ActivityWindow;
import org.helioviewer.jhv.gui.registry.CommandSpec.Effect;
import org.helioviewer.jhv.gui.status.HealthPanel;
import org.helioviewer.jhv.layers.Layers;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The activity record over the registry: a script or assistant that drove Studio can read back
 * what Studio did (its commands' answers and timings, the downloads, Core's output, the memory
 * state), and open the Activity window for the person watching.
 */
public final class ActivityCommands {

    private static final String KINDS = "[\"cmd\",\"cpu\",\"disk\",\"net\",\"mem\",\"core\",\"log\"]";

    private ActivityCommands() {}

    static void register() {
        CommandRegistry.add(new CommandSpec("activityLog",
                "Read Studio's activity record: commands from scripts and assistants with their answers and timings, downloads, disk, "
                        + "HelioFITS Core's output, memory changes and log lines, oldest first, after since_seq",
                Effect.READ,
                CommandRegistry.object("{\"since_seq\":{\"type\":\"integer\",\"minimum\":0,\"description\":\"Return events after this one; 0 (the default) for all still held, up to 5000\"},"
                        + "\"kinds\":{\"type\":\"array\",\"items\":{\"enum\":" + KINDS + "},\"description\":\"Only these kinds; default all\"},"
                        + "\"limit\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":5000,\"description\":\"At most this many events; default 500\"}}"),
                new JSONObject().put("type", "object").put("properties", new JSONObject(
                        "{\"events\":{\"type\":\"array\"},\"next_seq\":{\"type\":\"integer\"},\"driving\":{\"type\":[\"object\",\"null\"]},\"memory\":{\"type\":[\"object\",\"null\"]}}")),
                ActivityCommands::log, () -> true));
        CommandRegistry.add(new CommandSpec("healthRead",
                "Read how Studio and the computer are doing: what is slowing Studio in words, worst first, and up to five minutes of readings, one a second: "
                        + "how fast the window answers, movie rate, processors, memory, graphics, network, disk, free space and the work under way",
                Effect.READ,
                CommandRegistry.object("{\"seconds\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":300,\"description\":\"The last this many readings; default 60\"}}"),
                new JSONObject().put("type", "object").put("properties", new JSONObject("{\"findings\":{\"type\":\"array\"},\"readings\":{\"type\":\"array\"}}")),
                ActivityCommands::health, () -> true));
        CommandRegistry.add(new CommandSpec("healthFix",
                "Do what the health panel's button does: stopDownloads stops every layer's download and keeps the frames already here; "
                        + "freeMemory empties the cache of decoded frames, which decode again when they are next shown. To stop a recording, use recordStop",
                Effect.WRITE,
                CommandRegistry.object("{\"fix\":{\"enum\":[\"stopDownloads\",\"freeMemory\"],\"description\":\"What to do\"}}", "fix"),
                new JSONObject("{\"type\":\"object\",\"properties\":{\"stopped\":{\"type\":\"integer\"},\"freed_bytes\":{\"type\":\"integer\"}}}"),
                args -> "stopDownloads".equals(args.getString("fix")) ? new JSONObject().put("stopped", HealthPanel.stopDownloads())
                        : new JSONObject().put("freed_bytes", Layers.freeDecodedFrames()), () -> true));
        CommandRegistry.add(new CommandSpec("activityShow",
                "Open the Activity window, on one kind of line if light is given, so the person can watch what Studio does",
                Effect.UI,
                CommandRegistry.object("{\"light\":{\"enum\":" + KINDS + ",\"description\":\"Show only this kind of line; default all\"}}"),
                new JSONObject("{\"type\":\"object\",\"properties\":{}}"),
                args -> {
                    ActivityWindow.open(args.has("light") ? kind(args.getString("light")) : null);
                    return new JSONObject();
                }, () -> true));
    }

    /** The timelines as numbers, and what the rules make of them. A number this computer does not give is absent. */
    public static JSONObject health(JSONObject args) {
        List<Health> h = HealthRecorder.history();
        JSONArray findings = new JSONArray();
        for (HealthRules.Finding f : HealthRules.judge(h))
            findings.put(new JSONObject().put("level", f.level().name().toLowerCase(Locale.ROOT)).put("row", f.row().label).put("title", f.title()).put("detail", f.detail()));
        JSONArray readings = new JSONArray();
        for (Health x : h.subList(Math.max(0, h.size() - args.optInt("seconds", 60)), h.size())) {
            JSONObject o = new JSONObject().put("time", java.time.Instant.ofEpochMilli(x.timeMillis()).toString()).put("requests_open", x.open()).put("decodes", x.decodes())
                    .put("work", x.work()).put("detail", x.detail());
            put(o, "window_ms", x.window());
            put(o, "movie_fps", x.fps());
            put(o, "movie_fps_asked", x.ask());
            put(o, "cpu_studio", x.cpu());
            put(o, "cpu_all", x.cpuAll());
            put(o, "java_heap", x.heap());
            put(o, "java_gc", x.gc());
            put(o, "memory_all", x.memory());
            put(o, "graphics_upload_mb_s", x.upload());
            put(o, "graphics_replaced_mb_s", x.replaced());
            put(o, "graphics_load", x.gpu());
            put(o, "network_mb_s", x.net());
            put(o, "disk_read_mb_s", x.read());
            put(o, "disk_written_mb_s", x.written());
            put(o, "disk_free_gb", x.freeGb());
            readings.put(o);
        }
        return new JSONObject().put("findings", findings).put("readings", readings);
    }

    private static void put(JSONObject o, String key, double value) {
        if (!Double.isNaN(value))
            o.put(key, Math.round(value * 1000) / 1000.);
    }

    private static Activity.Kind kind(String name) {
        return Activity.Kind.valueOf(name.toUpperCase(Locale.ROOT));
    }

    public static JSONObject log(JSONObject args) {
        Set<Activity.Kind> kinds = EnumSet.noneOf(Activity.Kind.class);
        JSONArray k = args.optJSONArray("kinds");
        if (k != null)
            for (int i = 0; i < k.length(); i++)
                kinds.add(kind(k.getString(i)));
        int limit = args.optInt("limit", 500);
        List<Activity.Event> events = Activity.since(args.optLong("since_seq", 0), kinds, limit);
        JSONArray out = new JSONArray();
        long last = args.optLong("since_seq", 0);
        for (Activity.Event e : events) {
            out.put(new JSONObject().put("seq", e.seq()).put("time", java.time.Instant.ofEpochMilli(e.timeMillis()).toString())
                    .put("kind", e.kind().name().toLowerCase(Locale.ROOT)).put("source", e.source()).put("text", e.text()));
            last = e.seq();
        }
        // A full page answers where it stopped, so the caller asks again; otherwise everything held has been seen.
        long next = events.size() >= limit ? last : Math.max(last, Activity.nextSeq() - 1);
        JSONObject answer = new JSONObject().put("events", out).put("next_seq", next);
        Driver.State d = Driver.current(System.nanoTime());
        answer.put("driving", d == null ? JSONObject.NULL : new JSONObject().put("name", d.name()).put("label", d.label()).put("kind", d.kind().name().toLowerCase(Locale.ROOT))
                .put("command", d.command()).put("in_flight", d.inFlight()).put("pid", d.peer() == null ? JSONObject.NULL : d.peer().pid())
                .put("app", d.peer() == null || d.peer().app() == null ? JSONObject.NULL : d.peer().app()));
        MemoryHealth.Reading m = MemoryHealth.latest();
        answer.put("memory", m == null ? JSONObject.NULL : new JSONObject().put("level", m.level().name().toLowerCase(Locale.ROOT))
                .put("reason", m.reason()).put("advice", m.advice()).put("summary", m.summary()));
        return answer;
    }

}
