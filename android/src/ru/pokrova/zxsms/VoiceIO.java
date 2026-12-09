package ru.pokrova.zxsms;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;

/** Запись с микрофона, подготовка звука для Codec2, кодирование и воспроизведение голосовых ZX-SMS. */
public final class VoiceIO {
    private VoiceIO() {}

    public static final int MAX_SECONDS = 60;

    /** Запись в отдельном потоке. */
    public static final class Recorder {
        private AudioRecord rec;
        private int rate;
        private volatile boolean running;
        private short[] buf = new short[8000 * 8];
        private int n;
        private Thread th;
        public volatile int level; // 0..100 для индикатора

        /** @return false если микрофон недоступен */
        public boolean start() {
            int[] rates = {8000, 16000, 44100, 48000};
            for (int r : rates) {
                int min = AudioRecord.getMinBufferSize(r, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                if (min <= 0) continue;
                try {
                    AudioRecord a = new AudioRecord(MediaRecorder.AudioSource.MIC, r, AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT, Math.max(min, r / 5 * 2));
                    if (a.getState() == AudioRecord.STATE_INITIALIZED) {
                        rec = a;
                        rate = r;
                        break;
                    }
                    a.release();
                } catch (Exception ignored) {
                }
            }
            if (rec == null) return false;
            running = true;
            n = 0;
            rec.startRecording();
            th = new Thread(() -> {
                short[] chunk = new short[rate / 20];
                while (running) {
                    int got = rec.read(chunk, 0, chunk.length);
                    if (got <= 0) continue;
                    synchronized (this) {
                        if (n + got > rate * MAX_SECONDS) {
                            running = false;
                            break;
                        }
                        if (n + got > buf.length) buf = java.util.Arrays.copyOf(buf, Math.max(buf.length * 2, n + got));
                        System.arraycopy(chunk, 0, buf, n, got);
                        n += got;
                    }
                    int peak = 0;
                    for (int i = 0; i < got; i++) peak = Math.max(peak, Math.abs(chunk[i]));
                    level = Math.min(100, peak * 100 / 20000);
                }
            });
            th.start();
            return true;
        }

        public boolean isRunning() {
            return running;
        }

        public synchronized double seconds() {
            return rate == 0 ? 0 : n / (double) rate;
        }

        /** Остановить и вернуть PCM 8000 Гц. */
        public short[] stop() {
            running = false;
            try {
                if (th != null) th.join(500);
            } catch (InterruptedException ignored) {
            }
            try {
                rec.stop();
            } catch (Exception ignored) {
            }
            rec.release();
            short[] raw;
            synchronized (this) {
                raw = java.util.Arrays.copyOf(buf, n);
            }
            return to8k(raw, rate);
        }
    }

    /** Понижение частоты до 8000 Гц с фильтром (окно Хэннинга). */
    static short[] to8k(short[] in, int rate) {
        if (rate == 8000) return in;
        double ratio = rate / 8000.0;
        int taps = (int) Math.ceil(ratio * 4) | 1;
        double[] h = new double[taps];
        double sum = 0, fc = 0.45 / ratio;
        for (int i = 0; i < taps; i++) {
            int m = i - taps / 2;
            double sinc = m == 0 ? 2 * fc : Math.sin(2 * Math.PI * fc * m) / (Math.PI * m);
            h[i] = sinc * (0.5 - 0.5 * Math.cos(2 * Math.PI * i / (taps - 1)));
            sum += h[i];
        }
        int outN = (int) (in.length / ratio);
        short[] out = new short[outN];
        for (int k = 0; k < outN; k++) {
            double center = k * ratio, acc = 0;
            int c = (int) center;
            for (int i = 0; i < taps; i++) {
                int j = c + i - taps / 2;
                if (j >= 0 && j < in.length) acc += in[j] * h[i];
            }
            out[k] = (short) Math.max(-32768, Math.min(32767, acc / sum));
        }
        return out;
    }

    /** Убрать постоянную составляющую и низкий гул, выровнять громкость. */
    static short[] condition(short[] pcm) {
        double[] x = new double[pcm.length];
        double prevIn = 0, prevOut = 0;
        for (int i = 0; i < pcm.length; i++) { // ФВЧ ~100 Гц
            double y = 0.925 * (prevOut + pcm[i] - prevIn);
            prevIn = pcm[i];
            prevOut = y;
            x[i] = y;
        }
        double peak = 1;
        for (double v : x) peak = Math.max(peak, Math.abs(v));
        double g = Math.min(8.0, 22000 / peak);
        short[] out = new short[pcm.length];
        for (int i = 0; i < pcm.length; i++) out[i] = (short) Math.max(-32768, Math.min(32767, x[i] * g));
        return out;
    }

    /** Результат подготовки голосового: поток протокола и то, что услышит получатель. */
    public static final class Prepared {
        public ZxCodec.BitOut stream;
        public ZxVoice.Voice voice;
        public int bits, parts;
        public double seconds;
        public boolean truncated;
    }

    /** PCM -> тишина убрана -> Codec2 -> поток ZX (обрезаем, если не влезает в 32 SMS). */
    public static Prepared prepare(ZxCodec codec, short[] pcm8k, int mode) {
        short[] p = condition(ZxVoice.trimSilence(pcm8k));
        byte[] all = Codec2.encode(ZxVoice.CODEC2_MODE[mode], p);
        int bpf = ZxVoice.BYTES[mode];
        int nf = Math.min(all.length / bpf, ZxVoice.MAX_FRAMES);
        Prepared r = new Prepared();
        int budget = ZxCodec.MAX_PARTS * ZxCodec.PAYLOAD_BITS;
        while (true) {
            ZxVoice.Voice v = new ZxVoice.Voice();
            v.mode = mode;
            v.frames = new byte[nf][];
            for (int k = 0; k < nf; k++) v.frames[k] = java.util.Arrays.copyOfRange(all, k * bpf, (k + 1) * bpf);
            ZxCodec.BitOut s = codec.voiceStream(v);
            if (s.n <= budget || nf <= 1) {
                r.stream = s;
                r.voice = v;
                r.bits = s.n;
                r.parts = ZxCodec.partsFor(s.n);
                r.seconds = v.seconds();
                return r;
            }
            r.truncated = true;
            nf = (int) (nf * (budget / (double) s.n)) - 2;
        }
    }

    private static AudioTrack track;

    /** Проиграть голосовое (декодирование Codec2 -> динамик). */
    public static synchronized void play(ZxVoice.Voice v) {
        stopPlay();
        int bpf = ZxVoice.BYTES[v.mode];
        byte[] all = new byte[v.frames.length * bpf];
        for (int k = 0; k < v.frames.length; k++) System.arraycopy(v.frames[k], 0, all, k * bpf, bpf);
        short[] pcm = Codec2.decode(ZxVoice.CODEC2_MODE[v.mode], all);
        int rate = 8000;
        if (AudioTrack.getMinBufferSize(8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT) <= 0) {
            short[] up = new short[pcm.length * 2]; // 16000 Гц
            for (int i = 0; i < pcm.length; i++) {
                up[i * 2] = pcm[i];
                up[i * 2 + 1] = (short) ((pcm[i] + (i + 1 < pcm.length ? pcm[i + 1] : pcm[i])) / 2);
            }
            pcm = up;
            rate = 16000;
        }
        @SuppressWarnings("deprecation")
        AudioTrack t = new AudioTrack(AudioManager.STREAM_MUSIC, rate, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(pcm.length * 2, 4096), AudioTrack.MODE_STATIC);
        t.write(pcm, 0, pcm.length);
        t.play();
        track = t;
    }

    public static synchronized void stopPlay() {
        if (track != null) {
            try {
                track.stop();
            } catch (Exception ignored) {
            }
            track.release();
            track = null;
        }
    }
}
