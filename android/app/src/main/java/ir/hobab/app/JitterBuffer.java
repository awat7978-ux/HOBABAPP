package ir.hobab.app;

import java.util.ArrayDeque;

/** Queue of 10 ms PCM packets between the network and the speaker. All times in milliseconds. */
final class JitterBuffer {
    private final ArrayDeque<short[]> queue = new ArrayDeque<>();
    private int channels = 2, rate = 48000, samples;
    private int base = 120, target = 120;
    private boolean primed;
    private long dryAt = -1, lastTrouble;
    int gaps;

    synchronized void setBase(int ms) { base = target = ms; }

    synchronized int bufferedMs() { return samples / channels * 1000 / rate; }

    synchronized int targetMs() { return target; }

    synchronized int rate() { return rate; }

    synchronized int channels() { return channels; }

    synchronized void clear() { queue.clear(); samples = 0; primed = false; dryAt = -1; }

    synchronized void push(short[] packet, int r, int ch, long now) {
        if (r != rate || ch != channels) { clear(); rate = r; channels = ch; }
        if (dryAt >= 0) {
            // data came back quickly: network hiccup. A long pause only means the PC was silent.
            if (now - dryAt < 500) { gaps++; target = Math.min(500, target + 30); lastTrouble = now; }
            dryAt = -1;
        }
        queue.add(packet); samples += packet.length;
        if (bufferedMs() > target + 300) {            // after a long stall, skip ahead
            while (bufferedMs() > target) samples -= queue.remove().length;
            gaps++;
        }
        if (now - lastTrouble > 15000 && target > base) { target = Math.max(base, target - 10); lastTrouble = now; }
        notifyAll();
    }

    /** Next packet to play, or null while filling up. Corrects clock drift one frame at a time. */
    synchronized short[] pull(long now) {
        if (!primed) {
            if (bufferedMs() < target || queue.isEmpty()) return null;
            primed = true;
        }
        short[] p = queue.poll();
        if (p == null) { primed = false; dryAt = now; return null; }
        samples -= p.length;
        int ahead = bufferedMs() - target;
        if (ahead > 40) return resize(p, channels, -1);
        if (ahead < -40) return resize(p, channels, 1);
        return p;
    }

    private static short[] resize(short[] p, int ch, int delta) {
        int frames = p.length / ch, n = frames + delta;
        if (frames < 3) return p;
        short[] o = new short[n * ch];
        for (int i = 0; i < n; i++) {
            double x = i * (frames - 1.0) / (n - 1);
            int a = (int) x, b = Math.min(frames - 1, a + 1);
            for (int c = 0; c < ch; c++)
                o[i * ch + c] = (short) Math.round(p[a * ch + c] + (p[b * ch + c] - p[a * ch + c]) * (x - a));
        }
        return o;
    }
}
