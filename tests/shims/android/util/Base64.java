package android.util;

/**
 * JVM test shim for android.util.Base64 (NOT shipped in the APK).
 * Mirrors Android flag behaviour closely enough for MIME/JSON tests:
 * DEFAULT wraps at 76 chars with '\n'; NO_WRAP disables wrapping;
 * URL_SAFE uses the URL-safe alphabet; NO_PADDING strips '='.
 */
public final class Base64 {
    public static final int DEFAULT = 0;
    public static final int NO_PADDING = 1;
    public static final int NO_WRAP = 2;
    public static final int CRLF = 4;
    public static final int URL_SAFE = 8;

    private Base64() {}

    public static String encodeToString(byte[] input, int flags) {
        java.util.Base64.Encoder enc = (flags & URL_SAFE) != 0
                ? java.util.Base64.getUrlEncoder()
                : java.util.Base64.getEncoder();
        if ((flags & NO_PADDING) != 0) enc = enc.withoutPadding();
        String s = enc.encodeToString(input);
        if ((flags & NO_WRAP) == 0 && s.length() > 76) {
            String sep = (flags & CRLF) != 0 ? "\r\n" : "\n";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < s.length(); i += 76) {
                if (i > 0) sb.append(sep);
                sb.append(s, i, Math.min(i + 76, s.length()));
            }
            sb.append(sep);
            s = sb.toString();
        }
        return s;
    }

    public static byte[] decode(String str, int flags) {
        String cleaned = str.replaceAll("\\s", "");
        return ((flags & URL_SAFE) != 0
                ? java.util.Base64.getUrlDecoder()
                : java.util.Base64.getDecoder()).decode(cleaned);
    }
}
