package io.github.muzsielod.redmipixelshift;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;

/** Persists the last uncaught Java exception so it can be exported after restart. */
final class CrashLog {
    private static final String FILE_NAME = "last-crash.txt";
    private static boolean installed;

    private CrashLog() {}

    static synchronized void install(Context context) {
        if (installed) return;
        installed = true;
        final File target = new File(context.getFilesDir(), FILE_NAME);
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                StringWriter buffer = new StringWriter();
                PrintWriter writer = new PrintWriter(buffer);
                writer.println("RedmiPixelShift uncaught exception");
                writer.println("Thread: " + thread.getName());
                writer.println("Time: " + System.currentTimeMillis());
                error.printStackTrace(writer);
                writer.flush();
                try (FileOutputStream output = new FileOutputStream(target, false)) {
                    output.write(buffer.toString().getBytes(StandardCharsets.UTF_8));
                    output.flush();
                    output.getFD().sync();
                }
            } catch (Throwable ignored) {
                // Never prevent Android's normal crash handling.
            }
            if (previous != null) previous.uncaughtException(thread, error);
        });
    }

    static String read(Context context) {
        File file = new File(context.getFilesDir(), FILE_NAME);
        if (!file.isFile()) return "";
        try {
            byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "A previous crash log exists but could not be read: " + e;
        }
    }
}
