package org.helioviewer.jhv.layers;

import java.util.ArrayDeque;
import java.util.Set;

import javax.annotation.Nullable;

import org.helioviewer.jhv.image.ImageBuffer;
import org.helioviewer.jhv.view.View;

/**
 * The last few frames a layer showed, so Running difference can subtract the one N back in
 * playback order. Frames are kept by the object the layer showed, so the buffer a GPU upload reads
 * is never one the ring freed.
 */
final class DifferenceReference {

    static final int MAX_DELAY = org.helioviewer.jhv.image.ImageDisplaySettings.MAX_DIFFERENCE_DELAY;

    private record Entry(long milli, View.ImageData data) {}

    private final ArrayDeque<Entry> ring = new ArrayDeque<>();

    /** Remember a frame the layer just showed; capacity is delay + 1, the oldest beyond it is dropped. */
    synchronized void shown(long milli, View.ImageData data, int capacity) {
        if (!ring.isEmpty() && ring.peekLast().data() == data)
            return;
        ring.addLast(new Entry(milli, data));
        while (ring.size() > Math.max(1, capacity))
            ring.removeFirst();
    }

    /** The retained frame at that time, or null. */
    @Nullable
    synchronized View.ImageData at(long milli) {
        for (Entry e : ring)
            if (e.milli() == milli)
                return e.data();
        return null;
    }

    synchronized void clear() {
        ring.clear();
    }

    synchronized void collect(Set<ImageBuffer> retained) {
        for (Entry e : ring)
            retained.add(e.data().imageBuffer());
    }
}
