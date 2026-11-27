package com.rithwikkr0.soundsync.sync;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Milliseconds on monotonic clocks. Each guest owns its own instance. */
public final class SessionClock {
    private static final int WINDOW = 12;
    private final List<Sample> samples = new ArrayList<>();

    private static final class Sample {
        final long delay;
        final long offset;
        Sample(long delay, long offset) {
            this.delay = delay;
            this.offset = offset;
        }
    }

    public void observe(long guestSend, long hostReceive, long hostSend, long guestReceive) {
        if (guestReceive < guestSend || hostSend < hostReceive) {
            throw new IllegalArgumentException("Non-monotonic sample");
        }
        long delay = (guestReceive - guestSend) - (hostSend - hostReceive);
        if (delay < 0) throw new IllegalArgumentException("Invalid round trip");
        long offset = Math.round(((double)(hostReceive - guestSend) + (hostSend - guestReceive)) / 2.0);
        if (samples.size() == WINDOW) samples.remove(0);
        samples.add(new Sample(delay, offset));
    }

    public long hostTimeAt(long guestTime) {
        if (samples.isEmpty()) throw new IllegalStateException("Clock needs a sample");
        List<Sample> ranked = new ArrayList<>(samples);
        ranked.sort(Comparator.comparingLong(s -> s.delay));
        List<Long> offsets = new ArrayList<>();
        for (int i = 0; i < Math.min(3, ranked.size()); i++) offsets.add(ranked.get(i).offset);
        offsets.sort(Long::compare);
        int count = offsets.size();
        long median = Math.round((offsets.get((count - 1) / 2) / 2.0) + (offsets.get(count / 2) / 2.0));
        return guestTime + median;
    }

    public long positionAt(long guestTime, long hostAnchor, long position, long duration, boolean playing) {
        long elapsed = playing ? Math.max(0, hostTimeAt(guestTime) - hostAnchor) : 0;
        return Math.max(0, Math.min(duration, position + elapsed));
    }
}
