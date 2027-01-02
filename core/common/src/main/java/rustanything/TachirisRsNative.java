package rustanything;

import java.nio.ByteBuffer;

/**
 * SY-specific file
 *
 * JNI bridge into the Rust hot-path library ({@code libtachiris_rs.so}, crate
 * {@code rust/tachiris}): reader image transforms, webtoon strip slicing and
 * smart-search ranking.
 *
 * <p>Every native method takes this thread's error {@code String[2]} slot as its last argument.
 * On failure the Rust side writes the exception type and message into the slot and returns
 * {@code null}/0; {@link #check} throws it as a {@link RuntimeException}, which every Kotlin
 * call site catches to run its original implementation instead. A simple runtime exception is
 * enough here precisely because callers fall back; the fancy exception reconstruction of the
 * rust-anything bridge is not needed.
 *
 * <p>Strip slicing is a session: {@link #n_beginStrips} plans the layout and returns a handle,
 * {@link #n_stripInfo} reports the strip count, width and heights, {@link #n_nextStrip} produces
 * one strip's pixels at a time and {@link #n_endStrips} releases the plan. The frame buffer must
 * stay valid (the decoder frame open) for the whole session.
 */
public final class TachirisRsNative {
    private TachirisRsNative() {}

    private static final ThreadLocal<String[]> SLOTS = ThreadLocal.withInitial(() -> new String[2]);

    static {
        String path = System.getProperty("rust-anything.lib.tachiris_rs");
        if (path != null) {
            System.load(path);
        } else {
            System.loadLibrary("tachiris_rs");
        }
    }

    /** Forces the class, and so the library, to load; throws when unavailable. */
    public static void ensureLoaded() {}

    /** The crate version, for diagnostics. */
    public static native String n_version();

    /** Half a page for the paged reader: {@code 0} left, {@code 1} right side. */
    public static native byte[] n_splitInHalf(byte[] jpeg, boolean rightSide, int sidePadding, String[] slot);

    /** A quarter turn: 1 is 90° clockwise, 3 (or -1) counterclockwise, 2 half. */
    public static native byte[] n_rotate(byte[] jpeg, int quarterTurns, String[] slot);

    /** Both halves of a wide page stacked vertically: {@code true} right half on top. */
    public static native byte[] n_splitAndMerge(byte[] jpeg, boolean upperRight, String[] slot);

    /** A wide page split with a background-coloured gap in the middle. */
    public static native byte[] n_addCenterMargin(byte[] jpeg, int viewHeight, boolean landscape, String[] slot);

    /** {@code int[3] {kind, colorA, colorB}}: kind 0 white, 1 solid, 2 top-dark gradient, 3 bottom-dark. */
    public static native int[] n_chooseBackground(byte[] jpeg, boolean landscape, String[] slot);

    /**
     * Two decoded frames composed side by side; the buffers are the decoder's
     * direct {@code ByteBuffer}s, read in place.
     */
    public static native byte[] n_mergeFrames(
        ByteBuffer frame1, int w1, int h1, ByteBuffer frame2, int w2, int h2,
        boolean isLtr, int centerMargin, int bgArgb, String[] slot
    );

    /** Plans strip slicing over a decoded frame's direct buffer; 0 on failure. */
    public static native long n_beginStrips(ByteBuffer frame, int w, int h, int stripWidth, int stripBytes, String[] slot);

    /** {@code int[] {count, stripWidth, height of each strip}} of a session. */
    public static native int[] n_stripInfo(long handle);

    /** The next strip's ARGB pixels, empty after the last; the handle drives the order. */
    public static native int[] n_nextStrip(long handle, String[] slot);

    /** Releases the session; the frame buffer may be closed afterwards. */
    public static native void n_endStrips(long handle);

    /** The index of the best library match for a title, or -1 when nothing clears the threshold. */
    public static native int n_smartLibrarySearch(String title, String[] ogTitles, double threshold, String[] slot);

    /** A filesystem-safe filename (DiskUtil.buildValidFilename), or null on failure. */
    public static native String n_buildValidFilename(
        String name, int maxBytes, boolean disallowNonAscii, String[] slot);

    /**
     * Wave-1 pure units behind one dispatch entry; see RustWave1.kt for the
     * op codes and result encoding. Null with the slot set means the caller
     * runs its Kotlin fallback.
     */
    public static native String n_wave1(int op, String a, String b, long num, double dbl, String[] slot);

    /** Wave-2 pure units behind one dispatch entry; see RustWave2.kt. */
    public static native String n_wave2(int op, String a, String b, long num, double dbl, String[] slot);

    /** Wave-3 pure units behind one dispatch entry; see RustWave3.kt. */
    public static native String n_wave3(int op, String a, String b, long num, double dbl, String[] slot);

    /** Wave-4 pure units behind one dispatch entry; see RustWave4.kt. */
    public static native String n_wave4(int op, String a, String b, long num, double dbl, String[] slot);

    /** Wave-5 pure units behind one dispatch entry; see RustWave5.kt. */
    public static native String n_wave5(int op, String a, String b, long num, double dbl, String[] slot);

    /** This thread's error slot. */
    public static String[] slot() {
        return SLOTS.get();
    }

    /** Throws the error a failed call left in the slot, if any. */
    public static void check(String[] slot) {
        if (slot[0] != null) {
            String type = slot[0];
            String message = slot[1];
            slot[0] = null;
            slot[1] = null;
            throw new RuntimeException(type.isEmpty() ? message : type + ": " + message);
        }
    }
}
