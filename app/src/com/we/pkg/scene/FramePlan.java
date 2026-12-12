package com.we.pkg.scene;

import java.util.ArrayList;
import java.util.List;

/** One planned frame. The renderer clears and refills ops (the same DrawOp objects are reused). */
public class FramePlan {
    public int width, height;
    public int backgroundArgb = 0xFF000000;
    public List<DrawOp> ops = new ArrayList<DrawOp>();
    public List<String> warnings = new ArrayList<String>();
}
