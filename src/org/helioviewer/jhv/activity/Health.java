package org.helioviewer.jhv.activity;

/**
 * One second of how Studio and the computer are doing. {@link HealthRecorder} keeps the last five minutes
 * of these, {@link HealthRules} reads them, and the footer and the health panel draw them on one time axis.
 *
 * <p>Any number may be NaN: this system does not say, or there is nothing to measure (no movie playing).
 * A missing number is drawn as a gap and never as zero. Rates are per second, megabytes and gigabytes are decimal.
 *
 * @param window   milliseconds the event thread took to answer, or has been silent for so far
 * @param fps      movie frames shown per second; NaN when stopped
 * @param ask      the Play rate asked for; NaN when stopped or when playing by observation time
 * @param cpu      Studio's part of all the computer's processors, 0 to 1
 * @param cpuAll   everything running, Studio included, 0 to 1
 * @param heap     Java heap still in use after the last collection, over its maximum
 * @param gc       part of the last ten seconds the collector took
 * @param memory   the computer's memory in use, not counting what it can take back at once, 0 to 1
 * @param upload   image data sent to the graphics card
 * @param replaced the part of {@code upload} that had to push another frame out of the texture cache
 * @param gpu      the graphics card's load, 0 to 1, where the system says
 * @param net      bytes arriving over the network for Studio
 * @param open     requests waiting for or receiving an answer
 * @param read     Studio's reads from disk
 * @param written  Studio's writes to disk
 * @param decodes  frames being decoded or waiting for it
 * @param freeGb   free space on the fullest of the disks Studio writes to
 * @param work     what Studio is doing in a few words, or empty
 * @param detail   how far that has got; it changes while the work moves
 */
public record Health(long timeMillis, double window, double fps, double ask, double cpu, double cpuAll, double heap, double gc, double memory,
                     double upload, double replaced, double gpu, double net, int open, double read, double written, int decodes, double freeGb,
                     String work, String detail) {

    /** The facts only the event thread may read, taken by the same task that measures how fast it answers. */
    public record Facts(double fps, double ask, String work, String detail) {
        public static final Facts NONE = new Facts(Double.NaN, Double.NaN, "", "");
    }

    /** Work whose slow frames are its own business: a movie being exported plays as fast as it is captured. */
    public static final String EXPORT = "Export";

    public boolean exporting() {
        return work.startsWith(EXPORT);
    }

    /** Something was asked for and nothing came in this second. */
    public boolean waiting() {
        return open > 0 && net == 0;
    }
}
