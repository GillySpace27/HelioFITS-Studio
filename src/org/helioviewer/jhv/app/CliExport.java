package org.helioviewer.jhv.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import javax.swing.Timer;

import org.helioviewer.jhv.io.CommandLine;
import org.helioviewer.jhv.layers.Layers;

/**
 * -export png -out file: the command line as a thin client of Commands. Once the scene has an image
 * (from -state or -load) it asks for a Screenshot, the same stamped PNG the Movie panel writes, copies
 * it to -out and ends the process. It ends it with Runtime.halt, so no shutdown hook runs and nothing
 * is autosaved; Session.init is never called in this mode, so no autosave timer exists either.
 */
public final class CliExport {

    private static final int POLL_MS = 100;
    private static final long SETTLE_FROM_MS = 500; // the fixed wait never starts earlier than this after the run
    private static final long TIMEOUT_MS = 180_000;

    private static final java.util.concurrent.atomic.AtomicBoolean stateFailed = new java.util.concurrent.atomic.AtomicBoolean();
    // The -state load runs after the data sources answer, which can take seconds when the servers
    // are reachable; an image layer can exist before then, so a -state export waits for the load.
    private static final java.util.concurrent.atomic.AtomicBoolean stateLoaded = new java.util.concurrent.atomic.AtomicBoolean();

    public static void run() {
        boolean waitForState = CommandLine.hasStateArgument();
        Session.onNextStateLoad(ok -> {
            if (ok)
                stateLoaded.set(true);
            else
                stateFailed.set(true);
        });
        long t0 = System.currentTimeMillis();
        ExportReadiness[] ready = {null};
        Timer timer = new Timer(POLL_MS, null);
        timer.addActionListener(e -> {
            long now = System.currentTimeMillis();
            if (stateFailed.get())
                end(timer, CommandLine.Exit.INPUT_NOT_FOUND, "The state file could not be loaded.");
            else if (CommandLine.datasetFailed())
                end(timer, CommandLine.Exit.INPUT_NOT_FOUND, "The -dataset could not be loaded (see the log).");
            else if (now - t0 > TIMEOUT_MS)
                end(timer, CommandLine.Exit.EXPORT_FAILED, "Timed out waiting for an image.");
            else if (Layers.getActiveImageLayer() != null && (!waitForState || stateLoaded.get())) {
                if (ready[0] == null)
                    ready[0] = new ExportReadiness("jhv.exportSettleMs", ExportReadiness.DEFAULT_SETTLE_MS, Math.max(now, t0 + SETTLE_FROM_MS));
                if (ready[0].due(now)) {
                    timer.stop();
                    if (CommandLine.isStudyMode())
                        study();
                    else
                        shoot();
                }
            }
        });
        timer.start();
    }

    private static void shoot() {
        Commands.OperationContext context = new Commands.OperationContext(CliExport.class, null, null, "export.png", (c, ok, message, output) -> {
            if (!ok || output == null) {
                fail(CommandLine.Exit.EXPORT_FAILED, message);
                return;
            }
            try {
                Path out = Path.of(CommandLine.exportOut());
                if (out.toAbsolutePath().getParent() != null)
                    Files.createDirectories(out.toAbsolutePath().getParent());
                Path written = Path.of(output.contains("%04d") ? String.format(output, 1) : output);
                Files.copy(written, out, // a series reports its ffmpeg pattern; a screenshot is frame 1
                         StandardCopyOption.REPLACE_EXISTING);
                org.helioviewer.jhv.movie.ProcessingRecord.copySidecar(written, out); // <out>.hfrec, named and hashed for the copy
            } catch (IOException | RuntimeException ex) {
                fail(CommandLine.Exit.EXPORT_FAILED, "Could not write " + CommandLine.exportOut() + ": " + ex.getMessage());
                return;
            }
            Log.info("Exported " + CommandLine.exportOut());
            halt(CommandLine.Exit.OK);
        });
        if ("exr".equals(CommandLine.exportFormat()))
            org.helioviewer.jhv.movie.ExportMovie.startShot(context, null, true); // one layered EXR frame, written as frame 1 of a series
        else
            Commands.recordStart(context, new Commands.RecordStartInput("SHOT", null, null, null, null));
    }

    /** -study: the whole set in this process, then the exit code of the run. */
    private static void study() {
        try {
            String file = CommandLine.studyFile();
            org.helioviewer.jhv.study.Study study = org.helioviewer.jhv.study.StudyIO.read(Path.of(file));
            String state = CommandLine.stateFile();
            String sha = null;
            if (state != null && Files.isReadable(Path.of(state))) { // the scene on the line is the scene the run is stamped with
                sha = org.helioviewer.jhv.study.StudyIO.sha256(Path.of(state));
                study.setScene(state, sha);
            }
            String out = CommandLine.exportOut();
            new org.helioviewer.jhv.study.StudyRunner(study, out == null ? null : Path.of(out), sha,
                    new org.helioviewer.jhv.study.StudyRunner.Listener() {
                        @Override
                        public void progress(int done, int total, String name) {
                            if (!name.isEmpty())
                                Log.info("Study " + (done + 1) + "/" + total + ": " + name);
                        }

                        @Override
                        public void finished(org.helioviewer.jhv.study.StudyRunner.Result r) {
                            if (r.ok()) {
                                Log.info("Exported " + r.outputs().size() + " pictures to " + r.folder());
                                halt(CommandLine.Exit.OK);
                            } else
                                fail(CommandLine.Exit.EXPORT_FAILED, r.error() == null ? "cancelled" : r.error());
                        }
                    }).start();
        } catch (IOException | RuntimeException ex) {
            fail(CommandLine.Exit.EXPORT_FAILED, ex.getMessage());
        }
    }

    private static void end(Timer timer, CommandLine.Exit exit, String message) {
        timer.stop();
        fail(exit, message);
    }

    private static void fail(CommandLine.Exit exit, String message) {
        Log.error("Export failed: " + message);
        CommandLine.emit(System.err, "export failed: " + message);
        halt(exit);
    }

    private static void halt(CommandLine.Exit exit) {
        System.out.flush();
        System.err.flush();
        Runtime.getRuntime().halt(exit.code);
    }

    private CliExport() {}
}
