package com.railsecure.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;

public final class TimeUtil {
    public static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    public static final DateTimeFormatter IST_DISPLAY =
            DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm:ss 'IST'").withZone(IST);
    public static final DateTimeFormatter IST_SHORT =
            DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm 'IST'").withZone(IST);

    private TimeUtil() {}

    public static String formatIst(Instant instant) {
        return instant == null ? "" : IST_DISPLAY.format(instant);
    }

    public static String formatIstShort(Instant instant) {
        return instant == null ? "" : IST_SHORT.format(instant);
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
