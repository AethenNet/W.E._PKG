package com.we.pkg.encode;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** H.264 encoder + MP4 muxer (video, optional AAC track). */
public final class VideoEncoder {
    public static final class AudioSample {
        public byte[] data;
        public long ptsUs;
    }

    private final int w, h, fps;
    private final MediaCodec codec;
    private final MediaMuxer muxer;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private final byte[] yuv;
    private final int[] pixels;
    private final boolean semiPlanar;
    private int videoTrack = -1;
    private int audioTrack = -1;
    private boolean muxStarted;
    private final List<AudioSample> pendingAudio = new ArrayList<>();
    private long lastPtsUs;

    /** True when a hardware/software AVC encoder reports support for this size+rate. */
    public static boolean supportsSizeRate(int w, int h, int fps) {
        try {
            android.media.MediaCodecList list = new android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS);
            for (android.media.MediaCodecInfo info : list.getCodecInfos()) {
                if (!info.isEncoder()) continue;
                for (String type : info.getSupportedTypes()) {
                    if (!type.equalsIgnoreCase(MediaFormat.MIMETYPE_VIDEO_AVC)) continue;
                    android.media.MediaCodecInfo.VideoCapabilities vc = info.getCapabilitiesForType(type).getVideoCapabilities();
                    if (vc.isSizeSupported(w, h) && vc.areSizeAndRateSupported(w, h, fps)) return true;
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    public VideoEncoder(int width, int height, int fps, int bitrate, File outFile) throws IOException {
        this.w = width;
        this.h = height;
        this.fps = fps;
        this.yuv = new byte[width * height * 3 / 2];
        this.pixels = new int[width * height];
        MediaFormat fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        MediaCodec c = null;
        boolean planar = true;
        try {
            c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar);
            c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        } catch (Throwable t) {
            if (c != null) c.release();
            c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar);
            planar = false;
            c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        }
        this.codec = c;
        this.semiPlanar = !planar;
        this.codec.start();
        this.muxer = new MediaMuxer(outFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    }

    public void setAudioFormat(MediaFormat fmt) {
        audioTrack = muxer.addTrack(fmt);
    }

    public void queueAudio(byte[] data, long ptsUs) {
        AudioSample s = new AudioSample();
        s.data = data;
        s.ptsUs = ptsUs;
        if (muxStarted && audioTrack >= 0) writeAudio(s);
        else pendingAudio.add(s);
    }

    private void writeAudio(AudioSample s) {
        try {
            ByteBuffer buf = ByteBuffer.wrap(s.data);
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            bi.set(0, s.data.length, s.ptsUs, 0);
            muxer.writeSampleData(audioTrack, buf, bi);
        } catch (Throwable ignored) { }
    }

    public void encode(int[] argb, long ptsUs) {
        System.arraycopy(argb, 0, pixels, 0, pixels.length);
        Yuv.toYuv(pixels, yuv, w, h, semiPlanar);
        int in = -1;
        long deadline = System.currentTimeMillis() + 5000;
        while (in < 0 && System.currentTimeMillis() < deadline) in = codec.dequeueInputBuffer(10000);
        if (in < 0) throw new IllegalStateException("编码器无输入缓冲");
        ByteBuffer ib = codec.getInputBuffer(in);
        ib.clear();
        ib.put(yuv);
        codec.queueInputBuffer(in, 0, yuv.length, ptsUs, 0);
        lastPtsUs = ptsUs;
        drain(false);
    }

    private void drain(boolean endOfStream) {
        while (true) {
            int out = codec.dequeueOutputBuffer(info, endOfStream ? 20000 : 0);
            if (out == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) return;
                if (info.flags != 0) break;
                continue;
            } else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                videoTrack = muxer.addTrack(codec.getOutputFormat());
                muxer.start();
                muxStarted = true;
                for (AudioSample s : pendingAudio) writeAudio(s);
                pendingAudio.clear();
            } else if (out >= 0) {
                ByteBuffer ob = codec.getOutputBuffer(out);
                if (muxStarted && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                    muxer.writeSampleData(videoTrack, ob, info);
                }
                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                codec.releaseOutputBuffer(out, false);
                if (eos) return;
            }
            if (endOfStream && info.flags != 0 && out < 0) return;
            if (!endOfStream) {
                // keep draining until no more output
            }
        }
    }

    public void finish() {
        try {
            int in = codec.dequeueInputBuffer(20000);
            if (in >= 0) codec.queueInputBuffer(in, 0, 0, lastPtsUs + 1_000_000L / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            long deadline = System.currentTimeMillis() + 8000;
            while (System.currentTimeMillis() < deadline) {
                int out = codec.dequeueOutputBuffer(info, 10000);
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxStarted) {
                        videoTrack = muxer.addTrack(codec.getOutputFormat());
                        muxer.start();
                        muxStarted = true;
                    }
                    continue;
                }
                if (out < 0) continue;
                if (muxStarted && info.size > 0) {
                    muxer.writeSampleData(videoTrack, codec.getOutputBuffer(out), info);
                }
                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                codec.releaseOutputBuffer(out, false);
                if (eos) break;
            }
        } catch (Throwable ignored) { }
        try { codec.stop(); } catch (Throwable ignored) { }
        codec.release();
        try { if (muxStarted) muxer.stop(); } catch (Throwable ignored) { }
        muxer.release();
    }
}