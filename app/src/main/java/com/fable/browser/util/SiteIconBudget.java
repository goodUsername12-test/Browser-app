package com.fable.browser.util;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Applies only to Fable's regenerable site icons. No general cache or profile traversal. */
public final class SiteIconBudget {
    private SiteIconBudget() {}
    private static final int MIB = 1024 * 1024;
    public static int memoryBytes(long heap, boolean lowRam) {
        long ceiling = (lowRam ? 2L : 6L) * MIB;
        return (int) Math.max(MIB, Math.min(ceiling, heap / 48L));
    }

    // Weight by allocated storage. A minimum charge also bounds bookkeeping for tiny icons.
    public static int chargeBytes(int pixelsBytes) {
        return Math.max(32 * 1024, pixelsBytes);
    }

    public static int sample(int w, int h, int target) {
        if (w < 1 || h < 1 || target < 1) return 0;
        // BitmapFactory rounds samples to powers of two. Bound the LONG axis before decode.
        int factor = 1;
        while (Math.max(w, h) / factor >= 2L * target) factor *= 2;
        return factor;
    }

    public static String hex(byte[] digest) {
        String digits = "0123456789abcdef";
        char[] out = new char[2 * digest.length];
        int pos = 0;
        for (byte b : digest) {
            out[pos++] = digits.charAt((b & 255) >>> 4);
            out[pos++] = digits.charAt(b & 15);
        }
        return new String(out);
    }

    private static boolean owned(String name) {
        if (!(name.length() == 44 && name.endsWith(".png")) &&
                !(name.length() == 45 && name.endsWith(".none"))) return false;
        for (int i = 0; i < 40; i++) {
            char c = name.charAt(i);
            if (!(c >= '0' && c <= '9') && !(c >= 'a' && c <= 'f')) return false;
        }
        return true;
    }

    private static final class Entry {
        final File file;
        final long modified, length;
        final boolean expired;
        Entry(File file, long modified, long length, boolean expired) {
            this.file = file; this.modified = modified; this.length = length; this.expired = expired;
        }
    }

    /** Returns false if canceled or incomplete. Do not follow links, walk subtrees, or unlink rewrites. */
    public static boolean prune(File root, long now, long iconAge, long missAge, long maxBytes,
            int maxEntries, Set<String> protectedHashes, BooleanSupplier canceled) {
        if (canceled.getAsBoolean() || !Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) return false;
        File[] list = root.listFiles();
        if (list == null) return false;
        long total = 0;
        int count = 0;
        ArrayList<Entry> candidates = new ArrayList<>();
        for (File file : list) {
            if (canceled.getAsBoolean()) return false;
            String name = file.getName();
            if (!owned(name) || !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) continue;
            long time = file.lastModified(), bytes = file.length();
            total += bytes;
            count++;
            if (time <= 0 || time > now || protectedHashes.contains(name.substring(0, 40))) continue;
            long age = name.endsWith(".none") ? missAge : iconAge;
            candidates.add(new Entry(file, time, bytes, now - time >= age));
        }
        candidates.sort(Comparator.comparingInt((Entry e) -> e.expired ? 0 : 1).thenComparingLong(e -> e.modified));
        boolean complete = true;
        for (Entry e : candidates) {
            if (canceled.getAsBoolean()) return false;
            if (!e.expired && total <= maxBytes && count <= maxEntries) break;
            if (e.file.lastModified() != e.modified || e.file.length() != e.length ||
                    !Files.isRegularFile(e.file.toPath(), LinkOption.NOFOLLOW_LINKS)) continue;
            if (e.file.delete()) { total -= e.length; count--; }
            else complete = false;
        }
        return complete;
    }
}
