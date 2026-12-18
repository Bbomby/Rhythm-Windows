/*
 * Desktop stand-in for Media3's AudioProcessor (Apache-2.0, androidx/media), with the members
 * Rhythm's shared DSP uses. Same names and shapes as the real interface.
 */
package androidx.media3.common.audio;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

public interface AudioProcessor {

    final class StreamMetadata {
        public static final StreamMetadata DEFAULT = new StreamMetadata(0);
        public final long positionOffsetUs;
        public StreamMetadata(long positionOffsetUs) { this.positionOffsetUs = positionOffsetUs; }
    }

    final class AudioFormat {
        public static final AudioFormat NOT_SET = new AudioFormat(-1, -1, -1);
        public final int sampleRate;
        public final int channelCount;
        public final int encoding;
        public final int bytesPerFrame;

        public AudioFormat(int sampleRate, int channelCount, int encoding) {
            this.sampleRate = sampleRate;
            this.channelCount = channelCount;
            this.encoding = encoding;
            int bps = switch (encoding) {
                case androidx.media3.common.C.ENCODING_PCM_8BIT -> 1;
                case androidx.media3.common.C.ENCODING_PCM_16BIT -> 2;
                case androidx.media3.common.C.ENCODING_PCM_24BIT -> 3;
                case androidx.media3.common.C.ENCODING_PCM_32BIT, androidx.media3.common.C.ENCODING_PCM_FLOAT -> 4;
                default -> -1;
            };
            this.bytesPerFrame = bps > 0 && channelCount > 0 ? bps * channelCount : -1;
        }

        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof AudioFormat f)) return false;
            return sampleRate == f.sampleRate && channelCount == f.channelCount && encoding == f.encoding;
        }
        @Override public int hashCode() { return Objects.hash(sampleRate, channelCount, encoding); }
        @Override public String toString() { return "AudioFormat[sampleRate=" + sampleRate + ", channelCount=" + channelCount + ", encoding=" + encoding + "]"; }
    }

    final class UnhandledAudioFormatException extends Exception {
        public final AudioFormat inputAudioFormat;
        public UnhandledAudioFormatException(AudioFormat inputAudioFormat) {
            super("Unhandled input format: " + inputAudioFormat);
            this.inputAudioFormat = inputAudioFormat;
        }
    }

    ByteBuffer EMPTY_BUFFER = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder());

    AudioFormat configure(AudioFormat inputAudioFormat) throws UnhandledAudioFormatException;
    boolean isActive();
    void queueInput(ByteBuffer inputBuffer);
    void queueEndOfStream();
    ByteBuffer getOutput();
    boolean isEnded();
    @Deprecated void flush();
    default void flush(StreamMetadata streamMetadata) { flush(); }
    void reset();
}
