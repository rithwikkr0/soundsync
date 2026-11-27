import com.rithwikkr0.soundsync.sync.SessionClock;

public class ClockCheck {
    public static void main(String[] args) {
        SessionClock clock = new SessionClock();
        clock.observe(100, 608, 613, 121);
        clock.observe(200, 704, 704, 208);
        clock.observe(300, 805, 807, 312);
        clock.observe(400, 1400, 1400, 1100);
        check(clock.hostTimeAt(1000), 1500);
        check(clock.positionAt(3000, 1500, 200, 60000, true), 2200);
        check(clock.positionAt(500, 1500, 200, 60000, true), 200);
        check(clock.positionAt(3000, 1500, 200, 60000, false), 200);
        check(clock.positionAt(90000, 1500, 200, 60000, true), 60000);
        System.out.println("5 clock checks passed");
    }
    private static void check(long actual, long expected) {
        if (actual != expected) throw new AssertionError(actual + " != " + expected);
    }
}
