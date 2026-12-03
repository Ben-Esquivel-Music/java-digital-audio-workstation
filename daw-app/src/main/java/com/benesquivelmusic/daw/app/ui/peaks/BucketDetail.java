package com.benesquivelmusic.daw.app.ui.peaks;

/**
 * The per-frame summary of one base bucket of a {@link PeakPyramid}, so a
 * window edge that cuts the bucket is summarised exactly, to the frame,
 * without reading a raw sample on the FX thread (342-R33).
 *
 * <p>Per frame it holds the smallest and the largest finite sample across
 * all channels, and the sum and count of their squares. Built on a compute
 * thread; immutable and holding no reference to the buffer.</p>
 */
final class BucketDetail {

    private final long startFrame;
    private final float[] mins;
    private final float[] maxs;
    private final double[] squares;
    private final int[] counts;

    private BucketDetail(long startFrame, float[] mins, float[] maxs, double[] squares, int[] counts) {
        this.startFrame = startFrame;
        this.mins = mins;
        this.maxs = maxs;
        this.squares = squares;
        this.counts = counts;
    }

    /**
     * Summarises base bucket {@code bucket} of {@code audio}, up to the
     * shortest channel's end as {@link PeakPyramid#of} does. Compute thread.
     *
     * @param audio  the channel buffers
     * @param bucket the base bucket index
     * @return the bucket's per-frame detail
     */
    static BucketDetail of(float[][] audio, int bucket) {
        long frames = PeakPyramid.shortestChannel(audio);
        long start = (long) bucket * PeakPyramid.BASE_FRAMES_PER_BUCKET;
        int length = (int) Math.max(0L, Math.min(PeakPyramid.BASE_FRAMES_PER_BUCKET, frames - start));
        float[] mins = new float[length];
        float[] maxs = new float[length];
        double[] squares = new double[length];
        int[] counts = new int[length];
        for (int offset = 0; offset < length; offset++) {
            float lowest = Float.POSITIVE_INFINITY;
            float highest = Float.NEGATIVE_INFINITY;
            double sum = 0.0;
            int counted = 0;
            for (float[] channel : audio) {
                float sample = channel[(int) start + offset];
                if (Float.isFinite(sample)) {
                    lowest = Math.min(lowest, sample);
                    highest = Math.max(highest, sample);
                    sum += (double) sample * sample;
                    counted++;
                }
            }
            mins[offset] = lowest;
            maxs[offset] = highest;
            squares[offset] = sum;
            counts[offset] = counted;
        }
        return new BucketDetail(start, mins, maxs, squares, counts);
    }

    /**
     * Summarises the source frames {@code [from, to)}, which lie inside this
     * bucket. A range with no finite sample has a minimum above its maximum
     * and a mean square of {@code 0}.
     *
     * @param from the first source frame
     * @param to   the source frame after the range
     * @return the summary of the range
     */
    PeakPyramid.Peak summarise(long from, long to) {
        int first = (int) Math.max(0L, from - startFrame);
        int end = (int) Math.min(mins.length, to - startFrame);
        float min = Float.POSITIVE_INFINITY;
        float max = Float.NEGATIVE_INFINITY;
        double sum = 0.0;
        long counted = 0L;
        for (int offset = first; offset < end; offset++) {
            min = Math.min(min, mins[offset]);
            max = Math.max(max, maxs[offset]);
            sum += squares[offset];
            counted += counts[offset];
        }
        return new PeakPyramid.Peak(min, max, counted == 0L ? 0.0 : sum / counted);
    }
}
