package com.benesquivelmusic.daw.core.audio.classpath;

import com.benesquivelmusic.daw.sdk.audio.AudioProcessor;

/**
 * An insert of one channel that halves what it is given:
 * {@link InsertChainEditAllocationMain} builds its channel from these, so a
 * block through two or three of them comes out at a quarter or an eighth of
 * the input.
 */
public final class HalfGainProcessor implements AudioProcessor {

    @Override
    public void process(float[][] input, float[][] output, int frames) {
        for (int channel = 0; channel < output.length; channel++) {
            for (int frame = 0; frame < frames; frame++) {
                output[channel][frame] = input[channel][frame] * 0.5f;
            }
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
