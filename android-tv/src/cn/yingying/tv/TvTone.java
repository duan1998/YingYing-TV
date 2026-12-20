package cn.yingying.tv;

/** Shared TV interface colors. Artwork and video keep their original colors. */
final class TvTone {
    private TvTone() {}
    static final int BLACK = 0xff09090a;
    static final int INK   = 0xff101011;
    static final int WHITE = 0xfffafafa;
    static final int SUB   = 0xffbababd;
    static final int DIM   = 0xff929296;
    static final int PANEL = 0xff19191b;
    static final int TILE  = 0xff262628;
    static final int EDGE  = 0xff3a3a3c;
    static final int FOCUS = 0xffffffff;
    // Only the app emblem and live indicator keep a color accent.
    static final int BRAND = 0xff86efd2;
}
