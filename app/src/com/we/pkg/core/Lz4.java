package com.we.pkg.core;

import java.io.IOException;

/** Raw LZ4 block decompressor (no frame header), as used by Wallpaper Engine TEX mipmaps. */
public final class Lz4 {
    private Lz4() {}

    /** Receives decoded output chunks in order; {@code outPos} is the absolute output offset of {@code buf[off]}. */
    public interface Sink {
        void write(byte[] buf, int off, int len, long outPos) throws IOException;
    }

    /** Raw LZ4 block decompress. Returns bytes written. */
    public static int decompress(byte[] src, int srcOff, int srcLen, byte[] dst, int dstOff, int dstLen) throws IOException {
        final Decoder d = new Decoder(src, srcOff, srcLen);
        d.dst = dst;
        d.dstOff = dstOff;
        d.dstEnd = dstOff + dstLen;
        d.sink = null;
        d.run();
        return (int) (d.outPos - dstOff);
    }

    /** Convenience: decompress into a new buffer of exactly {@code expected} bytes. */
    public static byte[] decompress(byte[] src, int srcOff, int srcLen, int expected) throws IOException {
        if (expected < 0) throw new IOException("LZ4: negative expected size " + expected);
        byte[] out = new byte[expected];
        int n = decompress(src, srcOff, srcLen, out, 0, expected);
        if (n != expected) throw new IOException("LZ4: decompressed " + n + " bytes, expected " + expected);
        return out;
    }

    /**
     * Streaming raw LZ4 block decompress: output is delivered to {@code sink} in
     * order without ever materialising the whole output. A 128 KiB sliding
     * window (LZ4 back-references are at most 64 KiB) plus a 32 KiB staging
     * buffer are the only internal allocations.
     */
    public static long decompress(byte[] src, int srcOff, int srcLen, long expectedOut, Sink sink) throws IOException {
        final Decoder d = new Decoder(src, srcOff, srcLen);
        d.dst = null;
        d.sink = sink;
        d.expected = expectedOut;
        d.run();
        return d.outPos;
    }

    private static final class Decoder {
        private static final int WINDOW = 65536;
        private static final int CHUNK = 262144;
        private static final int CAP = WINDOW + 4 * CHUNK;

        final byte[] src;
        final int sEnd;
        int sp;
        final byte[] win = new byte[CAP];
        int winLen;
        long outPos;

        byte[] dst;
        int dstOff;
        int dstEnd;
        Sink sink;
        long expected = -1;

        Decoder(byte[] src, int srcOff, int srcLen) throws IOException {
            if (src == null) throw new IOException("LZ4: null buffer");
            if (srcOff < 0 || srcLen < 0 || srcOff + srcLen > src.length) {
                throw new IOException("LZ4: bad source range off=" + srcOff + " len=" + srcLen + " size=" + src.length);
            }
            this.src = src;
            this.sp = srcOff;
            this.sEnd = srcOff + srcLen;
        }

        private void emit(byte[] buf, int off, int len) throws IOException {
            if (sink != null) {
                sink.write(buf, off, len, outPos);
            } else {
                if (len > dstEnd - (int) outPos) throw new IOException("LZ4: output overflow");
                System.arraycopy(buf, off, dst, (int) outPos, len);
            }
            outPos += len;
        }

        private int shift() {
            if (winLen <= WINDOW) return winLen;
            System.arraycopy(win, winLen - WINDOW, win, 0, WINDOW);
            return WINDOW;
        }

        void run() throws IOException {
            while (sp < sEnd) {
                int token = src[sp++] & 0xFF;
                int litLen = token >>> 4;
                if (litLen == 15) {
                    int b;
                    do {
                        if (sp >= sEnd) throw new IOException("LZ4: truncated literal length");
                        b = src[sp++] & 0xFF;
                        litLen += b;
                        if (litLen < 0) throw new IOException("LZ4: literal length overflow");
                    } while (b == 255);
                }
                if (litLen > sEnd - sp) throw new IOException("LZ4: literal run past input end");
                int rem = litLen;
                while (rem > 0) {
                    int chunk = Math.min(rem, CHUNK);
                    if (winLen + chunk > CAP) winLen = shift();
                    System.arraycopy(src, sp, win, winLen, chunk);
                    emit(win, winLen, chunk);
                    winLen += chunk;
                    sp += chunk;
                    rem -= chunk;
                }
                if (sp >= sEnd) break;
                if (sEnd - sp < 2) throw new IOException("LZ4: truncated match offset");
                int off = (src[sp] & 0xFF) | ((src[sp + 1] & 0xFF) << 8);
                sp += 2;
                if (off == 0) throw new IOException("LZ4: zero match offset");
                if (off > outPos) throw new IOException("LZ4: match offset before output start");
                int matchLen = token & 0x0F;
                if (matchLen == 15) {
                    int b;
                    do {
                        if (sp >= sEnd) throw new IOException("LZ4: truncated match length");
                        b = src[sp++] & 0xFF;
                        matchLen += b;
                        if (matchLen < 0) throw new IOException("LZ4: match length overflow");
                    } while (b == 255);
                }
                matchLen += 4;
                int rem2 = matchLen;
                while (rem2 > 0) {
                    int chunk = Math.min(rem2, CHUNK);
                    if (winLen + chunk > CAP) winLen = shift();
                    if (off > winLen) throw new IOException("LZ4: match distance " + off + " beyond window " + winLen);
                    int dstPos = winLen;
                    int srcPos = winLen - off;
                    int left = chunk;
                    while (left > 0) {
                        int n = Math.min(dstPos - srcPos, left);
                        System.arraycopy(win, srcPos, win, dstPos, n);
                        srcPos = dstPos;
                        dstPos += n;
                        left -= n;
                    }
                    emit(win, winLen, chunk);
                    winLen += chunk;
                    rem2 -= chunk;
                }
            }
            if (expected >= 0 && outPos != expected) {
                throw new IOException("LZ4: decompressed " + outPos + " bytes, expected " + expected);
            }
        }
    }
}
