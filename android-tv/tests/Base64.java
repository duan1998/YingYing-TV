package android.util;

public final class Base64 {
    public static final int NO_WRAP = 2;
    public static byte[] decode(String in, int flags) {
        if (flags != NO_WRAP) throw new AssertionError();
        return java.util.Base64.getDecoder().decode(in);
    }
    public static String encodeToString(byte[] in, int flags) {
        if (flags != NO_WRAP) throw new AssertionError();
        return java.util.Base64.getEncoder().encodeToString(in);
    }
}
