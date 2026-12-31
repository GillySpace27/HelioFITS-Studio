package org.helioviewer.jhv.activity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.ToDoubleFunction;

/**
 * Says in words what the health timelines show. It reads the recorded numbers and nothing else, so what it
 * says can always be seen on the timelines, and a check can feed it any trouble.
 *
 * <p>It names a cause only where the numbers tell it from the others: a movie that is slow while another
 * program holds the processors is not a movie whose frames wait to be decoded. When nothing measured explains
 * a slow movie, it says that.
 *
 * <p>The limits are judgement, not measurement (2026-12-31); those for memory are {@link MemoryHealth}'s own.
 */
public final class HealthRules {

    public enum Level { OK, INFO, LOOK, ACT }

    /** The rows of the panel, in order. {@code letter} is the footer's, empty for a row that has none. */
    public enum Row {
        WORK("Studio did", ""), WINDOW("Window", ""), MOVIE("Movie", ""), CPU("CPU", "C"), MEMORY("Memory", "M"),
        GRAPHICS("Graphics", "G"), NETWORK("Network", "N"), DISK("Disk", "D"), SPACE("Free space", "");

        public final String label, letter;

        Row(String _label, String _letter) {
            label = _label;
            letter = _letter;
        }
    }

    /** What the panel's button offers. */
    public enum Fix { NONE, STOP_DOWNLOADS, STOP_EXPORT, FREE_MEMORY, MEMORY_SETTINGS, STORAGE_SETTINGS, TASK_MANAGER, SHOW_LOG }

    /** @param brief a few words for the footer; @param title one sentence; @param detail why, and what else fits */
    public record Finding(Level level, Row row, String brief, String title, String detail, Fix fix) {}

    static final int WINDOW_S = 10; // a state has to last this long before it is called one
    static final int SILENT_S = 15, STUCK_S = 20;
    static final double FROZEN_MS = 5000, HITCH_MS = 500;
    static final double SLOW = 0.8; // of the Play rate
    static final double SPACE_LOOK_GB = 5, SPACE_ACT_GB = 2.15; // Studio stops keeping Helioviewer frames below 2 GiB (JPIPStore)
    static final double OTHERS = 0.4, CPU_FULL = 0.8, REPLACED_MB = 100;

    private HealthRules() {}

    /** What is wrong, worst first; one OK or INFO finding when nothing is. Never empty. */
    public static List<Finding> judge(List<Health> h) {
        List<Finding> out = new ArrayList<>();
        if (h.isEmpty())
            return List.of(new Finding(Level.OK, Row.WORK, "", "No readings yet", "The first one comes a second or two after Studio starts.", Fix.NONE));
        Health now = h.getLast();
        space(h, now, out);
        memory(now, out);
        stuck(h, now, out);
        silent(h, now, out);
        if (out.isEmpty())
            frozen(h, now, out);
        if (out.isEmpty())
            slow(h, now, out);
        if (out.isEmpty() && now.open() > 0 && !now.work().isEmpty())
            out.add(new Finding(Level.INFO, Row.NETWORK, now.work(), sentence(now), "Data is arriving at " + rate(mean(h, WINDOW_S, Health::net)) + ". Nothing to do.", Fix.STOP_DOWNLOADS));
        if (out.isEmpty())
            out.add(new Finding(Level.OK, Row.WORK, "", "All well", "Nothing is holding Studio up, and memory and disk have room.", Fix.NONE));
        out.sort(Comparator.comparing((Finding f) -> f.level()).reversed()); // stable, so the order above breaks ties
        return List.copyOf(out);
    }

    private static void space(List<Health> h, Health now, List<Finding> out) {
        if (!(now.freeGb() < SPACE_LOOK_GB))
            return;
        double writing = mean(h, WINDOW_S, Health::written);
        String left = String.format(Locale.ROOT, "%.1f GB", now.freeGb());
        out.add(new Finding(now.freeGb() < SPACE_ACT_GB ? Level.ACT : Level.LOOK, Row.SPACE, "Disk nearly full", "Only " + left + " is free on a disk Studio writes to",
                writing >= 1 ? "Studio is writing " + rate(writing) + ", which fills it in about " + span(Math.max(60, now.freeGb() * 1000 / writing)) + "."
                        : "An export or a download can fail part of the way through.", Fix.STORAGE_SETTINGS));
    }

    private static void memory(Health now, List<Finding> out) {
        int s = severity(Row.MEMORY, now);
        if (s == 0)
            return;
        boolean full = now.heap() >= MemoryHealth.HEAP_TIGHT;
        String collecting = "Clearing it takes " + percent(now.gc()) + " of the time";
        out.add(new Finding(s == 2 ? Level.ACT : Level.LOOK, Row.MEMORY, s == 2 ? "Out of Java memory soon" : "Java memory is tight",
                full ? "Studio's Java memory is " + percent(now.heap()) + " full" : "Studio spends " + percent(now.gc()) + " of its time clearing Java memory",
                (full ? collecting + ", and everything else waits for that. " : "Everything else waits for that. ") + "Save your session, then close layers or shorten their time range.",
                Fix.FREE_MEMORY));
    }

    /** An export that says how far it has got, and has said the same for a while with nothing else going on. */
    private static void stuck(List<Health> h, Health now, List<Finding> out) {
        int s = still(h);
        if (s >= STUCK_S)
            out.add(new Finding(Level.LOOK, Row.WORK, "Export stuck for " + span(s), "The export has not moved for " + span(s),
                    "Studio is idle and writes nothing. Last seen: " + now.detail() + '.', Fix.STOP_EXPORT));
    }

    /** Seconds the export under way has stood still; 0 when there is none, it moves, or its stage has no count to watch. */
    public static int still(List<Health> h) {
        Health now = h.getLast();
        if (!now.exporting() || !now.detail().contains(" of ")) // recording until told to stop, or closing the file: no count to stand still
            return 0;
        return run(h, x -> x.detail().equals(now.detail()) && !(x.written() >= 0.1) && !(x.cpu() >= 0.05));
    }

    private static void silent(List<Health> h, Health now, List<Finding> out) {
        int s = silence(h);
        if (s >= SILENT_S)
            out.add(new Finding(Level.LOOK, Row.NETWORK, "No answer for " + span(s), "The server has sent nothing for " + span(s),
                    (now.open() == 1 ? "One request is" : now.open() + " requests are") + " open. The server may still be preparing the data, or it may be down. Studio is waiting, not working.",
                    Fix.STOP_DOWNLOADS));
    }

    /** Seconds up to now with something asked for and nothing arriving. */
    public static int silence(List<Health> h) {
        return run(h, Health::waiting);
    }

    private static void frozen(List<Health> h, Health now, List<Finding> out) {
        Health worst = now;
        for (Health x : h)
            if (x.window() > worst.window() || Double.isNaN(worst.window()))
                worst = x;
        if (!(worst.window() >= FROZEN_MS))
            return;
        long ago = (now.timeMillis() - worst.timeMillis()) / 1000;
        out.add(new Finding(Level.LOOK, Row.WINDOW, "Froze for " + span(worst.window() / 1000),
                "Studio's window froze for " + span(worst.window() / 1000) + (ago < 5 ? "" : ", " + span(ago) + " ago"),
                (worst.gc() >= MemoryHealth.GC_CRITICAL ? "Clearing Java memory took " + percent(worst.gc()) + " of that time. "
                        : worst.cpuAll() - worst.cpu() > OTHERS && worst.cpuAll() >= CPU_FULL ? "Other programs were using " + percent(worst.cpuAll() - worst.cpu()) + " of the processors. "
                        : "The log says what the window was busy with. ") + "It answers now.", Fix.SHOW_LOG));
    }

    private static void slow(List<Health> h, Health now, List<Finding> out) {
        if (run(h, x -> !x.exporting() && x.fps() < x.ask() * SLOW) < WINDOW_S)
            return;
        double cpu = mean(h, WINDOW_S, Health::cpu), others = mean(h, WINDOW_S, Health::cpuAll) - cpu, replaced = mean(h, WINDOW_S, Health::replaced);
        String movie = String.format(Locale.ROOT, "Movie at %.0f of %.0f frames a second", mean(h, WINDOW_S, Health::fps), now.ask());
        if (others > OTHERS && cpu + others >= CPU_FULL)
            out.add(new Finding(Level.LOOK, Row.CPU, "Another program is busy", movie + ": another program is busy",
                    "Other programs use " + percent(others) + " of the processors and Studio gets " + percent(cpu) + '.', Fix.NONE));
        else if (now.open() > 0)
            out.add(new Finding(Level.INFO, Row.NETWORK, "Frames still arriving", movie + ": frames are still arriving", sentence(now) + ", at " + rate(mean(h, WINDOW_S, Health::net)) + '.', Fix.STOP_DOWNLOADS));
        else if (mean(h, WINDOW_S, x -> x.decodes()) >= 1)
            out.add(new Finding(Level.LOOK, Row.CPU, "Decoding can't keep up", movie + ": decoding can't keep up",
                    "There is always a frame waiting to be decoded, and Studio uses " + percent(cpu) + " of the processors. Fewer layers or a lower Play rate would help.", Fix.TASK_MANAGER));
        else if (replaced >= REPLACED_MB)
            out.add(new Finding(Level.LOOK, Row.GRAPHICS, "Graphics memory too small", movie + ": too little graphics memory",
                    "Frames go back to the graphics card on every pass, " + rate(replaced) + ". Fewer layers or a shorter movie would stop that.", Fix.MEMORY_SETTINGS));
        else
            out.add(new Finding(Level.LOOK, Row.MOVIE, "Movie is slow", movie, "Nothing measured here explains it: the processors, memory, network and graphics memory all have room.", Fix.SHOW_LOG));
    }

    /** One reading of one row: 0 fine, 1 needs a look, 2 act now. What colours the lines, the graphs and the letters. */
    public static int severity(Row row, Health x) {
        return switch (row) {
            case WINDOW -> x.window() >= FROZEN_MS ? 2 : x.window() >= HITCH_MS ? 1 : 0;
            case MOVIE -> !x.exporting() && x.fps() < x.ask() * SLOW ? 1 : 0;
            case CPU -> x.cpuAll() - x.cpu() > OTHERS && x.cpuAll() >= CPU_FULL ? 1 : 0;
            case MEMORY -> x.heap() >= MemoryHealth.HEAP_CRITICAL || x.gc() >= MemoryHealth.GC_CRITICAL ? 2
                    : x.heap() >= MemoryHealth.HEAP_TIGHT || x.gc() >= MemoryHealth.GC_TIGHT ? 1 : 0;
            case SPACE -> x.freeGb() < SPACE_ACT_GB ? 2 : x.freeGb() < SPACE_LOOK_GB ? 1 : 0;
            case WORK, GRAPHICS, NETWORK, DISK -> 0; // one second of these says nothing: judge() looks at how long
        };
    }

    /** How a level colours a mark: as {@link #severity}. */
    public static int severity(Level level) {
        return level == Level.ACT ? 2 : level == Level.LOOK ? 1 : 0;
    }

    /** The row whose footer letter or graph stands for this one: D for both the disk and its free space. */
    public static Row footer(Row row) {
        return switch (row) {
            case SPACE, WORK -> Row.DISK;
            case WINDOW, MOVIE -> Row.CPU;
            default -> row;
        };
    }

    /**
     * The readings as a table for a feedback report, every five seconds, with what the rules say above it. Of the work under
     * way it gives only the kind: a layer's name can be a file's name, which is nobody's business but its owner's.
     */
    public static String table(List<Health> h) {
        StringBuilder sb = new StringBuilder();
        for (Finding f : judge(h))
            if (f.level() != Level.INFO && f.level() != Level.OK)
                sb.append(f.level()).append(": ").append(f.title()).append('\n');
        sb.append("  ago window_ms  fps/ask  cpu/all heap%  gc%  mem%  gpuMB/s replMB/s netMB/s open readMB/s writeMB/s decodes freeGB work\n");
        for (int i = (h.size() - 1) % 5; i < h.size(); i += 5) {
            Health x = h.get(i);
            sb.append(String.format(Locale.ROOT, "%4ds %9.0f %4.0f/%-3.0f %4.0f/%-3.0f %5.0f %4.0f %5.0f %8.0f %8.0f %7.2f %4d %7.1f %9.1f %7d %6.0f %s%n",
                    (h.getLast().timeMillis() - x.timeMillis()) / 1000, x.window(), x.fps(), x.ask(), x.cpu() * 100, x.cpuAll() * 100, x.heap() * 100, x.gc() * 100,
                    x.memory() * 100, x.upload(), x.replaced(), x.net(), x.open(), x.read(), x.written(), x.decodes(), x.freeGb(), x.work().split(" ", 2)[0]).replace("\r\n", "\n").replace("NaN", "  -"));
        }
        return sb.toString();
    }

    private static String sentence(Health x) {
        return x.detail().isEmpty() ? x.work() : x.work() + ": " + x.detail().substring(0, 1).toLowerCase(Locale.ROOT) + x.detail().substring(1);
    }

    /** How many readings in a row, up to now, are like this. */
    private static int run(List<Health> h, java.util.function.Predicate<Health> like) {
        int n = 0;
        while (n < h.size() && like.test(h.get(h.size() - 1 - n)))
            n++;
        return n;
    }

    /** The mean of the last {@code n} readings that have a value; NaN when none has. */
    static double mean(List<Health> h, int n, ToDoubleFunction<Health> what) {
        return h.subList(Math.max(0, h.size() - n), h.size()).stream().mapToDouble(what).filter(v -> !Double.isNaN(v)).average().orElse(Double.NaN);
    }

    public static String percent(double part) {
        return Double.isNaN(part) ? "n/a" : Math.round(part * 100) + "%";
    }

    public static String rate(double mb) {
        return Double.isNaN(mb) ? "n/a" : mb < 0.05 ? "0 MB/s" : String.format(Locale.ROOT, mb < 10 ? "%.1f MB/s" : "%.0f MB/s", mb);
    }

    public static String span(double seconds) {
        long s = Math.round(seconds);
        return s < 60 ? s + " s" : s < 600 && s % 60 != 0 ? s / 60 + " min " + s % 60 + " s" : Math.round(s / 60.) + " min";
    }

}
