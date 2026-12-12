package com.we.pkg.desk.preview;

import java.awt.image.BufferedImage;
import java.io.IOException;

/** Supplies already-decoded, already-scaled texture regions for the Java2D preview. */
public interface FrameSource {
    BufferedImage frame(String texPath, int page, int sx, int sy, int sw, int sh, int dw, int dh) throws IOException;

    void close();
}