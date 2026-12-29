package com.hiredworker;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Plain-text debug log at logs/hiredworker.log in the game/server folder.
 * Records hires, chat orders, targets, stuck events, deposits and errors
 * so a problem can be diagnosed from the file afterwards.
 */
public final class WorkerLog {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final long MAX_BYTES = 2_000_000L;
    private static Path logFile;

    private WorkerLog() {
    }

    public static synchronized void log(String message) {
        write(message, null);
    }

    public static synchronized void error(String message, Throwable throwable) {
        write(message, throwable);
    }

    private static void write(String message, Throwable throwable) {
        try {
            Path file = file();
            rotateIfNeeded(file);
            StringBuilder line = new StringBuilder()
                    .append('[').append(LocalDateTime.now().format(TIME)).append("] ")
                    .append(message).append('\n');
            if (throwable != null) {
                StringWriter stack = new StringWriter();
                throwable.printStackTrace(new PrintWriter(stack));
                line.append(stack);
            }
            Files.writeString(file, line.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // Logging must never break the game.
        }
    }

    private static Path file() throws IOException {
        if (logFile == null) {
            Path logsDir = FabricLoader.getInstance().getGameDir().resolve("logs");
            Files.createDirectories(logsDir);
            logFile = logsDir.resolve("hiredworker.log");
        }
        return logFile;
    }

    private static void rotateIfNeeded(Path file) throws IOException {
        if (Files.exists(file) && Files.size(file) > MAX_BYTES) {
            Path old = file.resolveSibling("hiredworker.old.log");
            Files.deleteIfExists(old);
            Files.move(file, old);
        }
    }
}
