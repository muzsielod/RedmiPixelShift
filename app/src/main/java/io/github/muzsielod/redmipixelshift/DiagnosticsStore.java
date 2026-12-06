package io.github.muzsielod.redmipixelshift;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Shared diagnostic state between the camera and analysis screens. */
final class DiagnosticsStore {
    private static final String PREFS = "redmi_pixel_shift_diagnostics";
    private static final String KEY_REPORT = "latest_report";
    private static final String KEY_CAPTURE_FOLDER = "latest_capture_folder";
    private static final String KEY_CAPTURE_NAMES = "latest_capture_names";

    private DiagnosticsStore() {}

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static void saveReport(Context context, String report) {
        prefs(context).edit().putString(KEY_REPORT, report == null ? "" : report).apply();
    }

    static String readReport(Context context) {
        return prefs(context).getString(KEY_REPORT, "");
    }

    static void saveCapture(Context context, Uri folder, List<String> names, String report) {
        StringBuilder joined = new StringBuilder();
        if (names != null) {
            for (String name : names) {
                if (name == null) continue;
                if (joined.length() > 0) joined.append('\n');
                joined.append(name);
            }
        }
        prefs(context).edit()
                .putString(KEY_CAPTURE_FOLDER, folder == null ? "" : folder.toString())
                .putString(KEY_CAPTURE_NAMES, joined.toString())
                .putString(KEY_REPORT, report == null ? "" : report)
                .apply();
    }

    static Uri readCaptureFolder(Context context) {
        String value = prefs(context).getString(KEY_CAPTURE_FOLDER, "");
        return value.isEmpty() ? null : Uri.parse(value);
    }

    static List<String> readCaptureNames(Context context) {
        String value = prefs(context).getString(KEY_CAPTURE_NAMES, "");
        if (value.isEmpty()) return Collections.emptyList();
        String[] parts = value.split("\\n");
        List<String> names = new ArrayList<>();
        for (String part : parts) if (!part.isEmpty()) names.add(part);
        return names;
    }

    static void appendReport(Context context, String addition) {
        SharedPreferences p = prefs(context);
        String previous = p.getString(KEY_REPORT, "");
        p.edit().putString(KEY_REPORT, previous + (addition == null ? "" : addition)).apply();
    }
}
