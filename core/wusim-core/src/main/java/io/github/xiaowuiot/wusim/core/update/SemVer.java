package io.github.xiaowuiot.wusim.core.update;

/**
 * 比较版本号：1.2.3、1.2.3-beta.1。预发布版本比正式版小；认不出的（比如 dev）当最小。
 */
public final class SemVer {

    private SemVer() {
    }

    public static int compare(String a, String b) {
        int[] x = core(a);
        int[] y = core(b);
        if (x == null || y == null) {
            return x == null ? (y == null ? 0 : -1) : 1;
        }
        for (int i = 0; i < 3; i++) {
            if (x[i] != y[i]) {
                return Integer.compare(x[i], y[i]);
            }
        }
        String pa = pre(a);
        String pb = pre(b);
        if (pa.isEmpty() || pb.isEmpty()) {
            return pa.isEmpty() ? (pb.isEmpty() ? 0 : 1) : -1;
        }
        String[] sa = pa.split("\\.");
        String[] sb = pb.split("\\.");
        for (int i = 0; i < Math.min(sa.length, sb.length); i++) {
            int c = sa[i].matches("\\d+") && sb[i].matches("\\d+")
                    ? Integer.compare(Integer.parseInt(sa[i]), Integer.parseInt(sb[i]))
                    : sa[i].compareTo(sb[i]);
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(sa.length, sb.length);
    }

    private static int[] core(String v) {
        if (v == null) {
            return null;
        }
        String s = v.startsWith("v") ? v.substring(1) : v;
        int dash = s.indexOf('-');
        String[] p = (dash < 0 ? s : s.substring(0, dash)).split("\\.");
        if (p.length != 3) {
            return null;
        }
        try {
            return new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String pre(String v) {
        int dash = v.indexOf('-');
        return dash < 0 ? "" : v.substring(dash + 1);
    }
}
