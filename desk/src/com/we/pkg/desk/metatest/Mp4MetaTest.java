package com.we.pkg.desk.metatest;

import com.we.pkg.meta.Mp4Meta;
import java.io.File;

/** java ...Mp4MetaTest <in> <out> <clear|custom|keep> [osText] [title] [author] [comment] */
public final class Mp4MetaTest {
    public static void main(String[] a) throws Exception {
        File in = new File(a[0]);
        File out = new File(a[1]);
        String mode = a.length > 2 ? a[2] : "clear";
        byte[] data = java.nio.file.Files.readAllBytes(in.toPath());
        Mp4Meta.Options o = new Mp4Meta.Options();
        if ("clear".equals(mode)) { o.clearAndroid = true; o.osVersion = null; }
        else if ("keep".equals(mode)) { o.clearAndroid = false; o.osVersion = null; }
        else { o.clearAndroid = false; o.osVersion = a.length > 3 ? a[3] : "Windows 11"; }
        if (a.length > 4) o.title = a[4];
        if (a.length > 5) o.author = a[5];
        if (a.length > 6) o.comment = a[6];
        byte[] res = Mp4Meta.rewrite(data, o);
        if (res == null) { System.out.println("rewrite failed"); return; }
        java.nio.file.Files.write(out.toPath(), res);
        System.out.println("ok " + in.length() + " -> " + out.length());
    }
}
