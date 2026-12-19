package org.schabi.newpipe.player.rvi;

import android.util.Log;

import java.io.File;
import java.io.RandomAccessFile;

/**
 * Makes a synthesized line louder by scaling its 16-bit PCM samples. Peaks go through a soft
 * limiter instead of clipping, so the voice gets louder without crackling and every line gets
 * the same gain (no ramp-up at the start of each line).
 */
final class ViLouder {
    private static final String TAG = "ViDub";
    /** samples below this stay linear; above it they bend smoothly towards full scale */
    private static final double KNEE = 0.55;

    private ViLouder() {
    }

    static void amplify(final File wav, final float volume) {
        if (volume <= 1f || !wav.exists()) {
            return;
        }
        try (RandomAccessFile f = new RandomAccessFile(wav, "rw")) {
            final byte[] all = new byte[(int) f.length()];
            f.readFully(all);
            if (all.length < 44 || all[0] != 'R' || all[1] != 'I' || all[8] != 'W') {
                return;
            }
            int bits = 16;
            int pos = 12;
            int dataStart = -1;
            int dataLen = 0;
            while (pos + 8 <= all.length) {
                final int len = le32(all, pos + 4);
                if (all[pos] == 'f' && all[pos + 1] == 'm' && all[pos + 2] == 't') {
                    bits = le16(all, pos + 8 + 14);
                } else if (all[pos] == 'd' && all[pos + 1] == 'a' && all[pos + 2] == 't') {
                    dataStart = pos + 8;
                    dataLen = Math.min(len < 0 ? Integer.MAX_VALUE : len,
                            all.length - dataStart);
                    break;
                }
                pos += 8 + len + (len & 1);
            }
            if (dataStart < 0 || bits != 16) {
                return;
            }
            // TTS output is quiet, with rare peaks: normalise to the loudest sample first so
            // "100%+" means the same for every line, then apply the user's extra gain
            int peak = 1;
            for (int i = dataStart; i + 1 < dataStart + dataLen; i += 2) {
                peak = Math.max(peak, Math.abs((short) le16(all, i)));
            }
            final double gain = Math.min(32767.0 * 0.9 / peak, 4.0) * volume;
            for (int i = dataStart; i + 1 < dataStart + dataLen; i += 2) {
                final double x = (short) le16(all, i) / 32768.0 * gain;
                final double a = Math.abs(x);
                final double y = a <= KNEE ? a
                        : KNEE + (1 - KNEE) * Math.tanh((a - KNEE) / (1 - KNEE));
                final int v = (int) Math.round(Math.copySign(y, x) * 32767);
                all[i] = (byte) v;
                all[i + 1] = (byte) (v >> 8);
            }
            f.seek(0);
            f.write(all);
        } catch (final Exception e) {
            Log.w(TAG, "could not amplify " + wav, e);
        }
    }

    private static int le16(final byte[] b, final int i) {
        return (b[i] & 0xff) | (b[i + 1] & 0xff) << 8;
    }

    private static int le32(final byte[] b, final int i) {
        return le16(b, i) | le16(b, i + 2) << 16;
    }
}
