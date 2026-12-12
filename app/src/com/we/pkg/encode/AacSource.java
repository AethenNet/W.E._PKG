package com.we.pkg.encode;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import com.we.pkg.core.Pkg;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Extracts project music (mp3) from a pkg, decodes ONLY up to the video duration
 * (exactly like 壁纸包工具 v8.1's encodeAudio(mp3, duration)), re-encodes AAC-LC,
 * and loops only if the track is shorter than the video.
 */
public final class AacSource {
    public interface Cancel { boolean stopped(); }

    public MediaFormat format;
    public String description = "";
    public final List<byte[]> samples = new ArrayList<>();
    public final List<Long> ptsUs = new ArrayList<>();

    public static AacSource prepare(File cacheDir, Pkg pkg, String projectJson, long totalUs, Cancel cancel) throws Exception {
        String path = findMusicPath(pkg, projectJson);
        if (path == null) return null;
        byte[] mp3 = pkg.read(path);
        if (mp3 == null) return null;
        File f = new File(cacheDir, "music.mp3");
        FileOutputStream fos = new FileOutputStream(f);
        fos.write(mp3);
        fos.close();

        MediaFormat pcmFmt[];
        byte[] pcm = decodePcm(f, totalUs, cancel, pcmFmt = new MediaFormat[1]);
        if (pcm == null || pcm.length == 0 || pcmFmt[0] == null) return null;
        AacSource src = encodeAac(pcm, pcmFmt[0], cancel);
        if (src == null) return null;
        src.description = path;
        src.fillTo(totalUs);
        return src;
    }

    private static byte[] decodePcm(File f, long maxUs, Cancel cancel, MediaFormat[] fmtOut) {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        try {
            ex.setDataSource(f.getAbsolutePath());
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                fmt = ex.getTrackFormat(i);
                String mime = fmt.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { track = i; break; }
            }
            if (track < 0) return null;
            ex.selectTrack(track);
            dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            dec.configure(fmt, null, null, 0);
            dec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            boolean inputDone = false, outputDone = false;
            while (!outputDone) {
                if (cancel != null && cancel.stopped()) throw new InterruptedException("用户停止");
                if (!inputDone) {
                    int in = dec.dequeueInputBuffer(10000);
                    if (in >= 0) {
                        ByteBuffer buf = dec.getInputBuffer(in);
                        long sampleTime = ex.getSampleTime();
                        if (sampleTime < 0 || sampleTime > maxUs) {
                            dec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            int n = ex.readSampleData(buf, 0);
                            if (n < 0) {
                                dec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                dec.queueInputBuffer(in, 0, n, sampleTime, 0);
                                ex.advance();
                            }
                        }
                    }
                }
                int o = dec.dequeueOutputBuffer(info, 10000);
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    fmtOut[0] = dec.getOutputFormat();
                } else if (o >= 0) {
                    ByteBuffer ob = dec.getOutputBuffer(o);
                    if (info.size > 0) {
                        byte[] b = new byte[info.size];
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        ob.get(b);
                        out.write(b);
                    }
                    dec.releaseOutputBuffer(o, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                }
            }
            return out.toByteArray();
        } catch (InterruptedException ie) {
            return null;
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (dec != null) { dec.stop(); dec.release(); } } catch (Throwable ignored) { }
            ex.release();
        }
    }

    private static AacSource encodeAac(byte[] pcm, MediaFormat pcmFmt, Cancel cancel) {
        MediaCodec enc = null;
        try {
            int sampleRate = pcmFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int channels = pcmFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            MediaFormat fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels);
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, 128000);
            fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, 2);
            fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536);
            enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();
            AacSource src = new AacSource();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int off = 0;
            final int bytesPerSec = sampleRate * 2 * channels;
            boolean inputDone = false, outputDone = false;
            while (!outputDone) {
                if (cancel != null && cancel.stopped()) return src;
                if (!inputDone) {
                    int in = enc.dequeueInputBuffer(10000);
                    if (in >= 0) {
                        ByteBuffer ib = enc.getInputBuffer(in);
                        ib.clear();
                        int chunk = Math.min(ib.capacity(), pcm.length - off);
                        long pts = (long) ((double) off * 1_000_000d / bytesPerSec);
                        if (chunk <= 0) {
                            enc.queueInputBuffer(in, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            ib.put(pcm, off, chunk);
                            enc.queueInputBuffer(in, 0, chunk, pts, 0);
                            off += chunk;
                        }
                    }
                }
                int o = enc.dequeueOutputBuffer(info, 10000);
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    src.format = enc.getOutputFormat();
                } else if (o >= 0) {
                    if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        ByteBuffer ob = enc.getOutputBuffer(o);
                        byte[] b = new byte[info.size];
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        ob.get(b);
                        src.samples.add(b);
                        src.ptsUs.add(info.presentationTimeUs);
                    }
                    enc.releaseOutputBuffer(o, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                }
            }
            return src;
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (enc != null) { enc.stop(); enc.release(); } } catch (Throwable ignored) { }
        }
    }

    /** Only if the track is shorter than the video: repeat packets to cover totalUs. */
    private void fillTo(long totalUs) {
        if (samples.isEmpty() || ptsUs.isEmpty()) return;
        long last = ptsUs.get(ptsUs.size() - 1);
        if (last >= totalUs) return;
        long period = last + 23_220L;
        int guard = 0;
        long t = period;
        while (t < totalUs && guard++ < 10000) {
            for (int i = 0; i < samples.size(); i++) {
                long p = ptsUs.get(i) + t;
                if (p >= totalUs) break;
                samples.add(samples.get(i));
                ptsUs.add(p);
            }
            t += period;
        }
        int n = 0;
        while (n < ptsUs.size() && ptsUs.get(n) < totalUs) n++;
        while (samples.size() > n) {
            samples.remove(samples.size() - 1);
            ptsUs.remove(ptsUs.size() - 1);
        }
    }

    private static String findMusicPath(Pkg pkg, String projectJson) {
        try {
            String proj = projectJson != null ? projectJson : pkg.readText("project.json");
            if (proj != null) {
                org.json.JSONObject j = new org.json.JSONObject(proj);
                org.json.JSONObject g = j.optJSONObject("general");
                org.json.JSONObject props = g == null ? null : g.optJSONObject("properties");
                org.json.JSONObject music = props == null ? null : props.optJSONObject("music");
                if (music != null) {
                    String value = music.optString("value", "");
                    org.json.JSONArray opts = music.optJSONArray("options");
                    if (opts != null) {
                        for (int i = 0; i < opts.length(); i++) {
                            org.json.JSONObject o = opts.optJSONObject(i);
                            if (o != null && o.optString("value").equals(value)) {
                                String label = o.optString("label");
                                if (pkg.find("sounds/" + label + ".mp3") != null) return "sounds/" + label + ".mp3";
                            }
                        }
                    }
                }
            }
            Pkg.Entry e = pkg.findSuffix(".mp3");
            return e == null ? null : e.path;
        } catch (Throwable t) {
            return null;
        }
    }
}
