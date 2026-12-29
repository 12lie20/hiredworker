package com.hiredworker;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Checks the public GitHub releases of this mod on startup. If a newer
 * version exists it is downloaded next to the current jar as a .update
 * file and swapped in when the game closes, so the next launch runs it.
 * No account or token is involved: releases are public downloads.
 */
public final class AutoUpdater {
    private static final String LATEST_RELEASE_API =
            "https://api.github.com/repos/12lie20/hiredworker/releases/latest";
    private static final Pattern TAG = Pattern.compile("\"tag_name\"\\s*:\\s*\"v?([0-9]+\\.[0-9]+\\.[0-9]+)\"");
    private static final Pattern ASSET_URL = Pattern.compile(
            "\"browser_download_url\"\\s*:\\s*\"(https://[^\"]*hiredworker-[0-9.]+\\.jar)\"");
    private static final Pattern ASSET_DIGEST = Pattern.compile(
            "\"digest\"\\s*:\\s*\"sha256:([0-9a-f]{64})\"");

    private static volatile String downloadedVersion;

    private AutoUpdater() {
    }

    public static Optional<String> downloadedVersion() {
        return Optional.ofNullable(downloadedVersion);
    }

    public static void checkInBackground() {
        Thread thread = new Thread(AutoUpdater::check, "hiredworker-updater");
        thread.setDaemon(true);
        thread.start();
    }

    private static void check() {
        try {
            ModContainer container = FabricLoader.getInstance()
                    .getModContainer(HiredWorkerMod.MOD_ID).orElse(null);
            if (container == null) {
                return;
            }
            String current = container.getMetadata().getVersion().getFriendlyString();
            Path modsDir = FabricLoader.getInstance().getGameDir().resolve("mods");
            applyPendingUpdate(modsDir, current);

            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(LATEST_RELEASE_API))
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "hiredworker-mod-updater")
                    .timeout(Duration.ofSeconds(15))
                    .GET().build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                WorkerLog.log("UPDATE check failed: HTTP " + response.statusCode());
                return;
            }
            Matcher tag = TAG.matcher(response.body());
            Matcher asset = ASSET_URL.matcher(response.body());
            if (!tag.find() || !asset.find()) {
                WorkerLog.log("UPDATE check: no release asset found");
                return;
            }
            String latest = tag.group(1);
            if (!isNewer(latest, current)) {
                WorkerLog.log("UPDATE up to date: " + current);
                return;
            }
            Path updateFile = modsDir.resolve("hiredworker-" + latest + ".jar.update");
            if (!Files.exists(updateFile)) {
                HttpRequest download = HttpRequest.newBuilder(URI.create(asset.group(1)))
                        .header("User-Agent", "hiredworker-mod-updater")
                        .timeout(Duration.ofSeconds(60))
                        .GET().build();
                HttpResponse<InputStream> file = client.send(download, HttpResponse.BodyHandlers.ofInputStream());
                if (file.statusCode() != 200) {
                    WorkerLog.log("UPDATE download failed: HTTP " + file.statusCode());
                    return;
                }
                Path temp = modsDir.resolve("hiredworker-" + latest + ".jar.part");
                try (InputStream in = file.body()) {
                    Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
                }
                Matcher digest = ASSET_DIGEST.matcher(response.body());
                if (digest.find() && !sha256(temp).equals(digest.group(1))) {
                    Files.deleteIfExists(temp);
                    WorkerLog.log("UPDATE checksum mismatch for " + latest + ", discarded");
                    return;
                }
                Files.move(temp, updateFile, StandardCopyOption.REPLACE_EXISTING);
            }
            downloadedVersion = latest;
            WorkerLog.log("UPDATE downloaded " + latest + " (current " + current
                    + "), will install on game close");
            Runtime.getRuntime().addShutdownHook(new Thread(
                    () -> applyPendingUpdate(modsDir, current), "hiredworker-update-apply"));
        } catch (Exception e) {
            WorkerLog.error("UPDATE check error", e);
        }
    }

    /** Swap a downloaded .update jar in and remove older hiredworker jars. */
    private static void applyPendingUpdate(Path modsDir, String currentVersion) {
        try (Stream<Path> files = Files.list(modsDir)) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".jar.update")).toList()) {
                String name = file.getFileName().toString();
                String version = name.substring("hiredworker-".length(), name.length() - ".jar.update".length());
                if (!isNewer(version, currentVersion)) {
                    Files.deleteIfExists(file);
                    continue;
                }
                Path target = modsDir.resolve("hiredworker-" + version + ".jar");
                Files.move(file, target, StandardCopyOption.REPLACE_EXISTING);
                try (Stream<Path> jars = Files.list(modsDir)) {
                    for (Path jar : jars.filter(p -> {
                        String n = p.getFileName().toString();
                        return n.startsWith("hiredworker-") && n.endsWith(".jar") && !p.equals(target);
                    }).toList()) {
                        try {
                            Files.deleteIfExists(jar);
                        } catch (IOException ignored) {
                            // Still locked by the running game; the next
                            // startup pass will remove it.
                        }
                    }
                }
                WorkerLog.log("UPDATE installed " + version);
            }
        } catch (IOException e) {
            WorkerLog.error("UPDATE apply error", e);
        }
    }

    private static boolean isNewer(String candidate, String current) {
        String[] a = candidate.split("\\.");
        String[] b = current.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int av = i < a.length ? parse(a[i]) : 0;
            int bv = i < b.length ? parse(b[i]) : 0;
            if (av != bv) {
                return av > bv;
            }
        }
        return false;
    }

    private static int parse(String part) {
        try {
            return Integer.parseInt(part.replaceAll("[^0-9].*$", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
