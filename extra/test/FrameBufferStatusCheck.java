package org.helioviewer.jhv.layers;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

import org.helioviewer.jhv.metadata.MetaData;
import org.helioviewer.jhv.time.JHVTime;
import org.helioviewer.jhv.timelines.CoverageTimelineLayer;
import org.helioviewer.jhv.view.View;

/**
 * Verifies the frame-buffering ordering, Dataset Coverage in-memory status tiers,
 * and aggregate scene readiness states used by the main playhead bar.
 */
public final class FrameBufferStatusCheck {

    private static int failures;

    private static void expect(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) {
        checkFrameOrder();
        checkCoverageStatus();
        checkAggregateStates();

        if (failures != 0) {
            System.out.println(failures + " frame-buffer check failure(s)");
            System.exit(1);
        }
        System.out.println("FrameBufferStatusCheck: all ok");
    }

    private static void checkFrameOrder() {
        StubView view = new StubView(20, 10);
        long t5 = view.getFrameTime(5).milli;
        long t15 = view.getFrameTime(15).milli;
        int[] order = FrameBufferer.buildFrameOrder(view, 19, t5, t15);
        int[] expectedPrefix = {10, 11, 12, 13, 14, 15, 5, 6, 7, 8, 9};
        expect("trimmed frame order starts at playhead and wraps inside trim",
                order.length == 20 && Arrays.equals(Arrays.copyOf(order, expectedPrefix.length), expectedPrefix));

        int[] sorted = order.clone();
        Arrays.sort(sorted);
        boolean allPresent = true;
        for (int i = 0; i < 20; i++)
            if (sorted[i] != i)
                allPresent = false;
        expect("trimmed frame order visits every frame exactly once", allPresent);

        StubView full = new StubView(8, 0);
        int[] fullOrder = FrameBufferer.buildFrameOrder(full, 7, 0, 0);
        expect("untrimmed order from frame 0 is sequential 0..7",
                Arrays.equals(fullOrder, new int[]{0, 1, 2, 3, 4, 5, 6, 7}));
    }

    private static void checkCoverageStatus() {
        expect("pending when not complete and not buffered",
                CoverageTimelineLayer.frameStatus(false, false) == CoverageTimelineLayer.FrameStatus.PENDING);
        expect("on-disk when complete and not buffered",
                CoverageTimelineLayer.frameStatus(true, false) == CoverageTimelineLayer.FrameStatus.ON_DISK);
        expect("in-memory when complete and buffered",
                CoverageTimelineLayer.frameStatus(true, true) == CoverageTimelineLayer.FrameStatus.IN_MEMORY);
        expect("in-memory takes precedence when buffered",
                CoverageTimelineLayer.frameStatus(false, true) == CoverageTimelineLayer.FrameStatus.IN_MEMORY);
    }

    private static void checkAggregateStates() {
        expect("empty with 0 layers", FrameBufferer.aggregateState(0, 0, 0) == FrameBufferer.BufferState.EMPTY);
        expect("empty with 0 on disk and 0 in RAM", FrameBufferer.aggregateState(2, 0, 0) == FrameBufferer.BufferState.EMPTY);
        expect("partial disk when 1 of 2 layers on disk", FrameBufferer.aggregateState(2, 1, 0) == FrameBufferer.BufferState.PARTIAL_DISK);
        expect("on disk when all layers on disk, none in RAM", FrameBufferer.aggregateState(2, 2, 0) == FrameBufferer.BufferState.ON_DISK);
        expect("partial RAM when 1 of 2 layers in RAM", FrameBufferer.aggregateState(2, 2, 1) == FrameBufferer.BufferState.PARTIAL_RAM);
        expect("full scene RAM when all enabled layers in RAM", FrameBufferer.aggregateState(2, 2, 2) == FrameBufferer.BufferState.FULL_SCENE_RAM);
    }

    private static final class StubView implements View {
        private final int count;
        private final int current;

        StubView(int _count, int _current) {
            count = _count;
            current = _current;
        }

        @Override
        public int getMaximumFrameNumber() {
            return count - 1;
        }

        @Override
        public int getCurrentFrameNumber() {
            return current;
        }

        @Override
        public JHVTime getFrameTime(int frame) {
            return new JHVTime(1_700_000_000_000L + frame * 60_000L);
        }

        @Override
        public JHVTime getFirstTime() {
            return getFrameTime(0);
        }

        @Override
        public JHVTime getLastTime() {
            return getFrameTime(count - 1);
        }

        @Override
        public int nearestFrame(JHVTime time) {
            long idx = Math.round((time.milli - 1_700_000_000_000L) / 60_000.0);
            return (int) Math.clamp(idx, 0, count - 1);
        }

        @Override
        public void setDataHandler(DataHandler dataHandler) {}

        @Override
        public boolean setNearestFrame(JHVTime time) {
            return true;
        }

        @Override
        public JHVTime getNearestTime(JHVTime time) {
            return getFrameTime(nearestFrame(time));
        }

        @Override
        public JHVTime getLowerTime(JHVTime time) {
            return getFrameTime(Math.max(0, nearestFrame(time) - 1));
        }

        @Override
        public JHVTime getHigherTime(JHVTime time) {
            return getFrameTime(Math.min(count - 1, nearestFrame(time) + 1));
        }

        @Override
        public MetaData getMetaData(JHVTime time) {
            return null;
        }

        @Override
        public AtomicBoolean getFrameCompletion(int frame) {
            return complete;
        }
    }
}
