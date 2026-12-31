package org.helioviewer.jhv.gui.status;

import java.util.List;

import org.helioviewer.jhv.activity.Health;
import org.helioviewer.jhv.movie.Player;

/** What only the event thread knows, for the health recorder: the movie's rate and the work under way. */
public final class HealthFeed {

    private HealthFeed() {}

    /** On the event thread, once a second. */
    public static Health.Facts facts() {
        List<ActivityRows.Row> rows = ActivityRows.rows().stream().filter(r -> !r.failed() && !"Background".equals(r.name())).toList();
        return new Health.Facts(Player.achievedFps(), Player.askedFps(), work(rows), rows.isEmpty() ? "" : told(rows).detail());
    }

    /** The row that speaks for all of them: an export first, since everything else waits for it. */
    private static ActivityRows.Row told(List<ActivityRows.Row> rows) {
        for (String export : new String[]{"Recording", "Export queue"})
            for (ActivityRows.Row r : rows)
                if (export.equals(r.name()))
                    return r;
        return rows.getFirst();
    }

    /** A name that stays the same while the work goes on, so that it draws as one bar. */
    static String work(List<ActivityRows.Row> rows) {
        if (rows.isEmpty())
            return "";
        ActivityRows.Row r = told(rows);
        if ("Recording".equals(r.name()) || "Export queue".equals(r.name()))
            return Health.EXPORT;
        if ("Python".equals(r.name()))
            return "Send to Python";
        if (r.detail().startsWith("Fourier"))
            return "Filtering " + r.name();
        return rows.size() > 1 ? "Loading " + rows.size() + " things" : "Loading " + r.name().replace("Loading...", "a layer");
    }

}
