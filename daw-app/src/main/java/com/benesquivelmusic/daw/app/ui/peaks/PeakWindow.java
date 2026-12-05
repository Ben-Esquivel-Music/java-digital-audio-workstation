package com.benesquivelmusic.daw.app.ui.peaks;

import com.benesquivelmusic.daw.sdk.visualization.WaveformData;

import java.util.Optional;
import java.util.function.IntFunction;

/**
 * The peaks of one clip's source window: the frames
 * {@code [round(firstFrame), round(endFrame))} of a buffer, clamped to the
 * source (342-R34). No frame outside the window is ever read into a column.
 *
 * <p>A column whose buckets lie inside the window reads the pyramid as it
 * is, on the source's 64-frame grid (342-R35, R37). A column at a window
 * edge is summarised exactly: the whole buckets inside the window, plus the
 * in-window frames of the edge bucket from its {@link BucketDetail}. While
 * an edge bucket's detail is pending, or after it failed, those frames are
 * left out of the column, its minimum, maximum and RMS alike (342-R42,
 * R43); a column with nothing left is not drawn.</p>
 *
 * <p>Immutable. Two windows are equal only when they hold the same pyramid,
 * the same bounds and the same details, so a view that compares them redraws
 * when an edge detail lands.</p>
 */
public final class PeakWindow {

    private static final long BUCKET_FRAMES = PeakPyramid.BASE_FRAMES_PER_BUCKET;
    private static final int NO_BUCKET = -1;

    private final PeakPyramid pyramid;
    private final long windowFirst;
    private final long windowEnd;
    private final long first;
    private final long end;
    private final int headBucket;
    private final int tailBucket;
    private final BucketDetail head;
    private final BucketDetail tail;

    private PeakWindow(PeakPyramid pyramid, long windowFirst, long windowEnd, long first, long end,
                       int headBucket, int tailBucket, BucketDetail head, BucketDetail tail) {
        this.pyramid = pyramid;
        this.windowFirst = windowFirst;
        this.windowEnd = windowEnd;
        this.first = first;
        this.end = end;
        this.headBucket = headBucket;
        this.tailBucket = tailBucket;
        this.head = head;
        this.tail = tail;
    }

    /**
     * The window {@code [firstFrame, endFrame)} of {@code pyramid}'s buffer.
     * {@code details} is asked once for each base bucket a window edge cuts,
     * and answers its detail, or {@code null} while it is pending or after it
     * failed.
     *
     * @param pyramid    the pyramid of the buffer
     * @param firstFrame the source frame at the window's start
     * @param endFrame   the source frame after the window
     * @param details    the ready detail of a base bucket, or {@code null}
     * @return the window; empty when no frame of the source lies in it
     */
    static PeakWindow of(PeakPyramid pyramid, double firstFrame, double endFrame,
                         IntFunction<BucketDetail> details) {
        if (!Double.isFinite(firstFrame) || !Double.isFinite(endFrame)) {
            return new PeakWindow(pyramid, 0L, 0L, 0L, 0L, NO_BUCKET, NO_BUCKET, null, null);
        }
        long windowFirst = Math.round(firstFrame);
        long windowEnd = Math.round(endFrame);
        long frames = pyramid.frames();
        long first = Math.clamp(windowFirst, 0L, frames);
        long end = Math.clamp(windowEnd, 0L, frames);
        if (end <= first) {
            return new PeakWindow(pyramid, windowFirst, windowEnd, first, first, NO_BUCKET, NO_BUCKET, null, null);
        }
        int headBucket = first % BUCKET_FRAMES != 0L ? (int) (first / BUCKET_FRAMES) : NO_BUCKET;
        // At the source's end the last bucket already stops at the window's end.
        int tailBucket = end % BUCKET_FRAMES != 0L && end < frames ? (int) (end / BUCKET_FRAMES) : NO_BUCKET;
        if (tailBucket == headBucket) {
            tailBucket = NO_BUCKET;
        }
        BucketDetail head = headBucket == NO_BUCKET ? null : details.apply(headBucket);
        BucketDetail tail = tailBucket == NO_BUCKET ? null : details.apply(tailBucket);
        return new PeakWindow(pyramid, windowFirst, windowEnd, first, end, headBucket, tailBucket, head, tail);
    }

    /**
     * Returns the first source frame of the window that lies in the source.
     *
     * @return the window's first frame, clamped to the source
     */
    public long first() {
        return first;
    }

    /**
     * Returns the source frame after the window, clamped to the source.
     *
     * @return the window's end frame
     */
    public long end() {
        return end;
    }

    /**
     * Returns whether no frame of the source lies in the window.
     *
     * @return {@code true} when there is nothing to draw
     */
    public boolean isEmpty() {
        return end <= first;
    }

    /**
     * Summarises the frames {@code [from, to)} of the window, for a column of
     * {@code framesPerColumn} frames. Never reads a raw sample.
     *
     * @param from            the first source frame of the column
     * @param to              the source frame after the column
     * @param framesPerColumn the frames one drawn column covers
     * @return the summary, or empty when the column holds no frame of the
     *         window or only frames whose detail is not ready
     */
    public Optional<PeakPyramid.Peak> read(double from, double to, double framesPerColumn) {
        double low = Math.max(from, first);
        double high = Math.min(to, end);
        if (!(low < high)) {
            return Optional.empty();
        }
        long bucketFrames = PeakPyramid.bucketFrames(pyramid.levelFor(framesPerColumn));
        long outwardFirst = (long) Math.floor(low / bucketFrames) * bucketFrames;
        long outwardEnd = Math.min(pyramid.frames(), (long) Math.ceil(high / bucketFrames) * bucketFrames);
        if (outwardFirst >= first && outwardEnd <= end) {
            return pyramid.read(low, high, framesPerColumn);
        }
        return exact(Math.max(outwardFirst, first), Math.min(outwardEnd, end));
    }

    /**
     * The overview of the window in {@code columns} equal columns, for the
     * Editor's waveform display. The columns partition the window as
     * requested, so a column outside the source is flat and silent and the
     * last column ends at the window's end.
     *
     * @param columns the column count; must be positive
     * @return the per-column minimum, maximum and RMS
     * @throws IllegalArgumentException if {@code columns} is not positive
     */
    public WaveformData waveform(int columns) {
        if (columns <= 0) {
            throw new IllegalArgumentException("columns must be positive: " + columns);
        }
        float[] min = new float[columns];
        float[] max = new float[columns];
        float[] rms = new float[columns];
        double framesPerColumn = (double) (windowEnd - windowFirst) / columns;
        for (int column = 0; column < columns; column++) {
            double from = windowFirst + column * framesPerColumn;
            double to = column == columns - 1 ? windowEnd : windowFirst + (column + 1) * framesPerColumn;
            int index = column;
            read(from, to, framesPerColumn).ifPresent(peak -> {
                min[index] = peak.min();
                max[index] = peak.max();
                rms[index] = (float) Math.sqrt(peak.meanSquare());
            });
        }
        return new WaveformData(min, max, rms, columns);
    }

    /** The exact summary of {@code [from, to)}, which lies inside the window. */
    private Optional<PeakPyramid.Peak> exact(long from, long to) {
        Sum sum = new Sum();
        long frames = pyramid.frames();
        int baseBuckets = pyramid.bucketCount(0);
        boolean partAtStart = from % BUCKET_FRAMES != 0L;
        if (partAtStart) {
            addPart((int) (from / BUCKET_FRAMES), from, Math.min(to, (from / BUCKET_FRAMES + 1L) * BUCKET_FRAMES), sum);
        }
        boolean partAtEnd = to < frames && to % BUCKET_FRAMES != 0L
                && !(partAtStart && to / BUCKET_FRAMES == from / BUCKET_FRAMES);
        if (partAtEnd) {
            long bucketStart = to / BUCKET_FRAMES * BUCKET_FRAMES;
            addPart((int) (to / BUCKET_FRAMES), Math.max(from, bucketStart), to, sum);
        }
        int bucket = (int) Math.ceilDiv(from, BUCKET_FRAMES);
        int wholeEnd = to >= frames ? baseBuckets : (int) (to / BUCKET_FRAMES);
        while (bucket < wholeEnd) {
            int level = 0;
            while (level + 1 < pyramid.levelCount()
                    && bucket % (1 << (level + 1)) == 0
                    && Math.min(bucket + (1 << (level + 1)), baseBuckets) <= wholeEnd) {
                level++;
            }
            int index = bucket >> level;
            sum.add(pyramid.min(level, index), pyramid.max(level, index),
                    pyramid.meanSquare(level, index), pyramid.framesIn(level, index));
            bucket = Math.min(baseBuckets, bucket + (1 << level));
        }
        return sum.peak();
    }

    private void addPart(int bucket, long from, long to, Sum sum) {
        BucketDetail detail = bucket == headBucket ? head : bucket == tailBucket ? tail : null;
        if (detail == null) {
            return;
        }
        PeakPyramid.Peak part = detail.summarise(from, to);
        sum.add(part.min(), part.max(), part.meanSquare(), to - from);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof PeakWindow that
                && pyramid == that.pyramid
                && windowFirst == that.windowFirst
                && windowEnd == that.windowEnd
                && first == that.first
                && end == that.end
                && head == that.head
                && tail == that.tail;
    }

    @Override
    public int hashCode() {
        int hash = System.identityHashCode(pyramid);
        hash = 31 * hash + Long.hashCode(windowFirst);
        hash = 31 * hash + Long.hashCode(windowEnd);
        hash = 31 * hash + Long.hashCode(first);
        hash = 31 * hash + Long.hashCode(end);
        hash = 31 * hash + System.identityHashCode(head);
        return 31 * hash + System.identityHashCode(tail);
    }

    /** Pools buckets and parts, the mean square weighted by frames as {@link PeakPyramid#read} does. */
    private static final class Sum {
        private float min = Float.POSITIVE_INFINITY;
        private float max = Float.NEGATIVE_INFINITY;
        private double weightedSquares;
        private long weight;
        private boolean included;

        void add(float partMin, float partMax, double meanSquare, long frames) {
            min = Math.min(min, partMin);
            max = Math.max(max, partMax);
            weightedSquares += meanSquare * (double) frames;
            weight += frames;
            included = true;
        }

        Optional<PeakPyramid.Peak> peak() {
            if (!included) {
                return Optional.empty();
            }
            if (min > max) {
                return Optional.of(new PeakPyramid.Peak(0.0f, 0.0f, 0.0));
            }
            return Optional.of(new PeakPyramid.Peak(min, max, weight == 0L ? 0.0 : weightedSquares / weight));
        }
    }
}
