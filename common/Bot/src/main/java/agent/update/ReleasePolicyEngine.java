package agent.update;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Strict numeric and prerelease comparison. Invalid/oversized versions are rejected. */
public final class ReleasePolicyEngine {
    private static final Pattern VERSION = Pattern.compile(
            "^v?(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)(?:\\.(0|[1-9][0-9]*))?(?:-([0-9A-Za-z.-]+))?(?:\\+[0-9A-Za-z.-]+)?$");

    private ReleasePolicyEngine() {
    }

    /** @return negative, zero, positive, or null when either version is invalid. */
    public static Integer compare(String left, String right) {
        Matcher a = VERSION.matcher(left.trim());
        Matcher b = VERSION.matcher(right.trim());
        if (!a.matches() || !b.matches()) {
            return null;
        }
        for (int index = 1; index <= 3; index++) {
            Long x = parseLong(a.group(index) == null ? "0" : a.group(index));
            Long y = parseLong(b.group(index) == null ? "0" : b.group(index));
            if (x == null || y == null) {
                return null;
            }
            if (!x.equals(y)) {
                return Long.compare(x, y);
            }
        }
        String x = a.group(4) == null ? "" : a.group(4);
        String y = b.group(4) == null ? "" : b.group(4);
        if (x.equals(y)) {
            return 0;
        }
        if (x.isEmpty()) {
            return 1;
        }
        if (y.isEmpty()) {
            return -1;
        }
        String[] xs = x.split("\\.", -1);
        String[] ys = y.split("\\.", -1);
        for (int index = 0; index < Math.min(xs.length, ys.length); index++) {
            if (xs[index].equals(ys[index])) {
                continue;
            }
            Long xn = parseLong(xs[index]);
            Long yn = parseLong(ys[index]);
            if (xn != null && yn != null) {
                return Long.compare(xn, yn);
            }
            if (xn != null) {
                return -1;
            }
            if (yn != null) {
                return 1;
            }
            return xs[index].compareTo(ys[index]);
        }
        return Integer.compare(xs.length, ys.length);
    }

    public static boolean needs(String current, String minimum, String target) {
        Integer below = compare(current, minimum);
        Integer meets = compare(target, minimum);
        Integer newer = compare(target, current);
        return below != null && below < 0 && meets != null && meets >= 0 && newer != null && newer > 0;
    }

    private static Long parseLong(String value) {
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
