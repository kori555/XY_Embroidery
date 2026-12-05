package stick.testkit;

/** Knappe Zusicherungen für die Tests — ohne Fremdbibliothek. */
public final class Check {

    private Check() {
    }

    public static void isTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    public static void isFalse(boolean condition, String message) {
        isTrue(!condition, message);
    }

    public static void equal(Object expected, Object actual, String message) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(message + ": erwartet <" + expected + ">, war <" + actual + ">");
        }
    }

    public static void near(double expected, double actual, double tolerance, String message) {
        if (!(Math.abs(expected - actual) <= tolerance)) {
            throw new AssertionError(message + ": erwartet " + expected + " ± " + tolerance + ", war " + actual);
        }
    }

    public static void atMost(double limit, double actual, String message) {
        if (!(actual <= limit)) {
            throw new AssertionError(message + ": höchstens " + limit + " erlaubt, war " + actual);
        }
    }

    public static void atLeast(double limit, double actual, String message) {
        if (!(actual >= limit)) {
            throw new AssertionError(message + ": mindestens " + limit + " verlangt, war " + actual);
        }
    }

    public static <T extends Throwable> T throwsAny(Class<T> type, Runnable body, String message) {
        try {
            body.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
            throw new AssertionError(message + ": falsche Ausnahme " + t, t);
        }
        throw new AssertionError(message + ": keine Ausnahme geworfen");
    }
}
