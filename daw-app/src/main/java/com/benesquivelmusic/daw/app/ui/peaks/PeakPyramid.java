package com.benesquivelmusic.daw.app.ui.peaks;

import com.benesquivelmusic.daw.sdk.visualization.WaveformData;

import java.util.Optional;

/**
 * A multi-resolution summary of one audio buffer, so a paint reads a few
 * buckets per pixel column instead of every sample (342-R3).
 *
 * <p>The base level holds one bucket per {@value #BASE_FRAMES_PER_BUCKET}
 * frames; each level above halves the bucket count, up to a single bucket.
 * A bucket holds the smallest and the largest sample across all channels
 * (342-R2: one envelope folded across the channels, never a mono sum) and
 * the mean square of those samples, the true power the Editor's RMS fill
 * shows. NaN and infinite samples are left out. The frame count is the
 * shortest channel's length, so no channel is read past its end.</p>
 *
 * <p>Immutable and holding no reference to the buffer it summarises, so a
 * cache can key it weakly on that buffer.</p>
 */
public final class PeakPyramid {

    /** Frames summarised by one bucket of the base level. */
    public static final int BASE_FRAMES_PER_BUCKET = 64;

    private static final PeakPyramid EMPTY = new PeakPyramid(0L, new float[0][], new float[0][], new float[0][]);

    /**
     * The summary of a frame range.
     *
     * @param min        the smallest sample, across all channels
     * @param max        the largest sample, across all channels
     * @param meanSquare the mean of the squared samples
     */
    public record Peak(float min, float max, double meanSquare) {
    }

    private final long frames;
    private final float[][] mins;
    private final float[][] maxs;
    private final float[][] meanSquares;

    private PeakPyramid(long frames, float[][] mins, float[][] maxs, float[][] meanSquares) {
        this.frames = frames;
        this.mins = mins;
        this.maxs = maxs;
        this.meanSquares = meanSquares;
    }

    /**
     * Summarises {@code audio}. An absent, empty or malformed buffer yields
     * the empty pyramid.
     *
     * @param audio the channel buffers, may be {@code null}
     * @return the pyramid of the buffer
     */
    public static PeakPyramid of(float[][] audio) {
        long frames = shortestChannel(audio);
        if (frames <= 0L) {
            return EMPTY;
        }
        int levelCount = levelCount(frames);
        float[][] mins = new float[levelCount][];
        float[][] maxs = new float[levelCount][];
        float[][] meanSquares = new float[levelCount][];
        summariseBase(audio, frames, mins, maxs, meanSquares);
        for (int level = 1; level < levelCount; level++) {
            summariseParents(level, frames, mins, maxs, meanSquares);
        }
        return new PeakPyramid(frames, mins, maxs, meanSquares);
    }

    /**
     * Returns the frame count the pyramid summarises.
     *
     * @return the frames of the buffer's shortest channel
     */
    public long frames() {
        return frames;
    }

    /**
     * Returns whether there is nothing to draw.
     *
     * @return {@code true} for an empty or malformed buffer
     */
    public boolean isEmpty() {
        return frames == 0L;
    }

    /**
     * Summarises the frames {@code [firstFrame, endFrame)}, clamped to
     * {@code [0, frames)}, at the coarsest level whose bucket is no wider than
     * {@code framesPerColumn}: below the base level each base bucket is
     * read whole, never a raw sample.
     *
     * @param firstFrame      the first frame of the range
     * @param endFrame        the frame after the range
     * @param framesPerColumn the frames one drawn column covers
     * @return the summary, or empty when no frame of the source lies in the range
     */
    public Optional<Peak> read(double firstFrame, double endFrame, double framesPerColumn) {
        double from = Math.max(0.0, firstFrame);
        double to = Math.min((double) frames, endFrame);
        if (!(from < to)) {
            return Optional.empty();
        }
        int level = levelFor(framesPerColumn);
        long bucketFrames = bucketFrames(level);
        int bucketCount = mins[level].length;
        int firstBucket = (int) Math.min(bucketCount - 1L, (long) Math.floor(from / bucketFrames));
        int endBucket = (int) Math.min(bucketCount, (long) Math.ceil(to / bucketFrames));
        float min = Float.POSITIVE_INFINITY;
        float max = Float.NEGATIVE_INFINITY;
        double weightedSquares = 0.0;
        long weight = 0L;
        for (int bucket = firstBucket; bucket < endBucket; bucket++) {
            min = Math.min(min, mins[level][bucket]);
            max = Math.max(max, maxs[level][bucket]);
            long bucketWeight = framesIn(level, bucket);
            weightedSquares += meanSquares[level][bucket] * (double) bucketWeight;
            weight += bucketWeight;
        }
        if (min > max) {
            return Optional.of(new Peak(0.0f, 0.0f, 0.0));
        }
        return Optional.of(new Peak(min, max, weight == 0L ? 0.0 : weightedSquares / weight));
    }

    /**
     * The overview of the frames {@code [firstFrame, endFrame)} in
     * {@code columns} equal columns, for the Editor's waveform display. A
     * column outside the source is flat and silent.
     *
     * @param firstFrame the first frame of the window
     * @param endFrame   the frame after the window
     * @param columns    the column count; must be positive
     * @return the per-column minimum, maximum and RMS
     * @throws IllegalArgumentException if {@code columns} is not positive
     */
    public WaveformData waveform(double firstFrame, double endFrame, int columns) {
        if (columns <= 0) {
            throw new IllegalArgumentException("columns must be positive: " + columns);
        }
        float[] min = new float[columns];
        float[] max = new float[columns];
        float[] rms = new float[columns];
        double framesPerColumn = (endFrame - firstFrame) / columns;
        for (int column = 0; column < columns; column++) {
            double from = firstFrame + column * framesPerColumn;
            int index = column;
            read(from, from + framesPerColumn, framesPerColumn).ifPresent(peak -> {
                min[index] = peak.min();
                max[index] = peak.max();
                rms[index] = (float) Math.sqrt(peak.meanSquare());
            });
        }
        return new WaveformData(min, max, rms, columns);
    }

    private int levelFor(double framesPerColumn) {
        int level = 0;
        while (level + 1 < mins.length && bucketFrames(level + 1) <= framesPerColumn) {
            level++;
        }
        return level;
    }

    private long framesIn(int level, int bucket) {
        long bucketFrames = bucketFrames(level);
        return Math.min(bucketFrames, frames - bucket * bucketFrames);
    }

    private static long bucketFrames(int level) {
        return (long) BASE_FRAMES_PER_BUCKET << level;
    }

    private static long shortestChannel(float[][] audio) {
        if (audio == null || audio.length == 0) {
            return 0L;
        }
        long shortest = Long.MAX_VALUE;
        for (float[] channel : audio) {
            shortest = Math.min(shortest, channel == null ? 0L : channel.length);
        }
        return shortest;
    }

    private static int levelCount(long frames) {
        long buckets = bucketCount(frames, 0);
        int levels = 1;
        while (buckets > 1L) {
            buckets = (buckets + 1L) / 2L;
            levels++;
        }
        return levels;
    }

    private static long bucketCount(long frames, int level) {
        long bucketFrames = bucketFrames(level);
        return (frames + bucketFrames - 1L) / bucketFrames;
    }

    private static void summariseBase(float[][] audio, long frames,
                                      float[][] mins, float[][] maxs, float[][] meanSquares) {
        int buckets = (int) bucketCount(frames, 0);
        float[] min = new float[buckets];
        float[] max = new float[buckets];
        float[] meanSquare = new float[buckets];
        for (int bucket = 0; bucket < buckets; bucket++) {
            int start = bucket * BASE_FRAMES_PER_BUCKET;
            int end = (int) Math.min(frames, (long) start + BASE_FRAMES_PER_BUCKET);
            float lowest = Float.POSITIVE_INFINITY;
            float highest = Float.NEGATIVE_INFINITY;
            double squares = 0.0;
            int counted = 0;
            for (float[] channel : audio) {
                for (int frame = start; frame < end; frame++) {
                    float sample = channel[frame];
                    if (Float.isFinite(sample)) {
                        lowest = Math.min(lowest, sample);
                        highest = Math.max(highest, sample);
                        squares += (double) sample * sample;
                        counted++;
                    }
                }
            }
            min[bucket] = lowest;
            max[bucket] = highest;
            meanSquare[bucket] = counted == 0 ? 0.0f : (float) (squares / counted);
        }
        mins[0] = min;
        maxs[0] = max;
        meanSquares[0] = meanSquare;
    }

    private static void summariseParents(int level, long frames,
                                         float[][] mins, float[][] maxs, float[][] meanSquares) {
        float[] childMin = mins[level - 1];
        float[] childMax = maxs[level - 1];
        float[] childMeanSquare = meanSquares[level - 1];
        long childFrames = bucketFrames(level - 1);
        int buckets = (childMin.length + 1) / 2;
        float[] min = new float[buckets];
        float[] max = new float[buckets];
        float[] meanSquare = new float[buckets];
        for (int bucket = 0; bucket < buckets; bucket++) {
            int left = 2 * bucket;
            int right = left + 1;
            long leftWeight = Math.min(childFrames, frames - left * childFrames);
            if (right < childMin.length) {
                long rightWeight = Math.min(childFrames, frames - right * childFrames);
                min[bucket] = Math.min(childMin[left], childMin[right]);
                max[bucket] = Math.max(childMax[left], childMax[right]);
                meanSquare[bucket] = (float) ((childMeanSquare[left] * (double) leftWeight
                        + childMeanSquare[right] * (double) rightWeight) / (leftWeight + rightWeight));
            } else {
                min[bucket] = childMin[left];
                max[bucket] = childMax[left];
                meanSquare[bucket] = childMeanSquare[left];
            }
        }
        mins[level] = min;
        maxs[level] = max;
        meanSquares[level] = meanSquare;
    }
}
