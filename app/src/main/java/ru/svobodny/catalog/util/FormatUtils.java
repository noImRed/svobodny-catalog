package ru.svobodny.catalog.util;

import java.text.DecimalFormat;

/** Display formatting for ratings, prices, sizes and error messages. */
public final class FormatUtils {
    private FormatUtils() { }

    public static String shortPrice(double price) {
        if (price <= 0) return "Бесплатно";
        return new DecimalFormat("#,##0 ₽").format(price);
    }

    public static String votes(long count) {
        return count <= 0 ? "0" : new DecimalFormat("#,##0").format(count);
    }

    public static String fileSize(long bytes) {
        if (bytes <= 0) return "—";
        if (bytes < 1024L * 1024) return (bytes / 1024) + " КБ";
        return new DecimalFormat("0.0").format(bytes / (1024d * 1024d)) + " МБ";
    }

    /** Clamps an error message to a safe length for UI display. */
    public static String safeError(Exception e) {
        String message = e == null ? null : e.getMessage();
        if (message == null) return "";
        return message.length() > 120 ? message.substring(0, 120) : message;
    }

    /** Formats an API timestamp ("2026-12-02T19:22:57.087+00:00" or "2026-12-04 15:03:05.530") as dd.MM.yyyy. */
    public static String formatIsoDate(String timestamp) {
        if (timestamp == null || timestamp.length() < 10) return "";
        try {
            java.text.SimpleDateFormat input = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT);
            java.util.Date date = input.parse(timestamp.substring(0, 10));
            if (date == null) return "";
            return new java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.ROOT).format(date);
        } catch (Exception e) {
            return "";
        }
    }
}
