package com.benesquivelmusic.daw.core.audio.classpath;

import com.benesquivelmusic.daw.sdk.audio.AudioProcessor;

/**
 * A {@link HalfGainProcessor} whose every block allocates a new array:
 * {@link InsertChainEditAllocationMain} measures a channel that holds it after
 * the plain one, so a test can show that the measurement reports an
 * allocation on the render thread.
 */
public final class AllocatingHalfGainProcessor implements AudioProcessor {

    @Override
    public void process(float[][] input, float[][] output, int frames) {
        for (int channel = 0; channel < output.length; channel++) {
            float[] halved = new float[frames];
            for (int frame = 0; frame < frames; frame++) {
                halved[frame] = input[channel][frame] * 0.5f;
            }
            System.arraycopy(halved, 0, output[channel], 0, frames);
        }
    }

    @Override
    public void reset() {
    }

    @Override
    public int getInputChannelCount() {
        return 1;
    }

    @Override
    public int getOutputChannelCount() {
        return 1;
    }
}
