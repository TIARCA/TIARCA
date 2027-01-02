package io.mrarm.irc.util;

public class FormatUtils {

    private static final String[] BYTE_SIZE_SUFFIXES = new String[] { "B", "KB", "MB", "GB" };

    public static int getByteFormatUnit(long size) {
        int i;
        //noinspection StatementWithEmptyBody
        for (i = 0; size > 1024 && i < BYTE_SIZE_SUFFIXES.length - 1; i++, size /= 1024);
        return i;
    }

    public static String formatByteSize(long size, int unit) {
        int safeUnit = Math.max(0, Math.min(unit, BYTE_SIZE_SUFFIXES.length - 1));
        long divisor = 1L << (10 * safeUnit);
        long value = size / divisor;
        long decimal = (size % divisor) * 10 / divisor;
        return value + (decimal != 0 ? ("." + Math.abs(decimal)) : "") +
                BYTE_SIZE_SUFFIXES[safeUnit];
    }

    public static String formatByteSize(long size) {
        return formatByteSize(size, getByteFormatUnit(size));
    }

}
