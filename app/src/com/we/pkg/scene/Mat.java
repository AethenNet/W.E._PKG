package com.we.pkg.scene;

/** 3x3 row-major 2D affine matrix. Maps (x,y) -> (m[0]x+m[1]y+m[2], m[3]x+m[4]y+m[5]). */
public final class Mat {
    private Mat() { }

    public static float[] identity() {
        return new float[] { 1, 0, 0, 0, 1, 0, 0, 0, 1 };
    }

    /** Returns a*b (apply b first, then a). */
    public static float[] mul(float[] a, float[] b) {
        float[] r = new float[9];
        for (int row = 0; row < 2; row++) {
            for (int col = 0; col < 3; col++) {
                r[row * 3 + col] = a[row * 3 + 0] * b[0 * 3 + col]
                        + a[row * 3 + 1] * b[1 * 3 + col]
                        + a[row * 3 + 2] * b[2 * 3 + col];
            }
        }
        r[6] = 0; r[7] = 0; r[8] = 1;
        return r;
    }

    public static float[] translate(float tx, float ty) {
        return new float[] { 1, 0, tx, 0, 1, ty, 0, 0, 1 };
    }

    public static float[] scale(float sx, float sy) {
        return new float[] { sx, 0, 0, 0, sy, 0, 0, 0, 1 };
    }

    /** Rotation in the given space; angle is in degrees, positive is counter clockwise in y-up space. */
    public static float[] rotate(float deg) {
        double r = Math.toRadians(deg);
        float c = (float) Math.cos(r), s = (float) Math.sin(r);
        return new float[] { c, -s, 0, s, c, 0, 0, 0, 1 };
    }

    public static float[] transform(float[] m, float x, float y) {
        return new float[] { m[0] * x + m[1] * y + m[2], m[3] * x + m[4] * y + m[5] };
    }
}
