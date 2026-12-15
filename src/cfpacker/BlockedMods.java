package cfpacker;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Gets files whose CurseForge authors disabled third-party (API) downloads, in this order:
 * <ol>
 *   <li>the blocked-mods folder, where files downloaded by hand from curseforge.com are kept
 *       and reused across runs (also picked up from the user's Downloads folder);</li>
 *   <li>Modrinth, when the author published the byte-identical jar there (matched by SHA-1);</li>
 *   <li>unless disabled, the CurseForge CDN URL derived from the file id. This goes around the
 *       author's opt-out and the CurseForge API terms; see NOTES.md.</li>
 * </ol>
 */
final class BlockedMods {
    static final String MODRINTH = "https://api.modrinth.com/v2";

    /** A required file CurseForge would not hand out. */
    record Blocked(String modName, String fileName, long fileId, String sha1, Path dest, String pageUrl) {}

    private final Http http;
    private final Path cacheDir;
    private final Path downloadsDir;
    private final boolean useCdn;

    BlockedMods(Http http, Path cacheDir, Path downloadsDir, boolean useCdn) {
        this.http = http;
        this.cacheDir = cacheDir;
        this.downloadsDir = downloadsDir;
        this.useCdn = useCdn;
    }

    /** Places every file it can; returns the ones still missing. */
    List<Blocked> resolve(List<Blocked> blocked) throws IOException {
        if (blocked.isEmpty()) return blocked;
        System.out.println(blocked.size() + " file(s) are blocked from API download; trying the blocked-mods folder "
                + cacheDir + ", Modrinth" + (useCdn ? " and the CurseForge CDN" : ""));
        List<Blocked> left = new ArrayList<>();
        for (Blocked b : blocked) {
            if (!fromLocal(b)) left.add(b);
        }
        if (!left.isEmpty()) left = fromModrinth(left);
        if (!left.isEmpty() && useCdn) left = fromCdn(left);
        return left;
    }

    /**
     * Last resort: the CurseForge CDN path derived from the file id
     * ({@code files/<id / 1000>/<id % 1000>/<fileName>}), verified against CurseForge's SHA-1.
     */
    private List<Blocked> fromCdn(List<Blocked> blocked) {
        List<Blocked> left = new ArrayList<>();
        for (Blocked b : blocked) {
            boolean ok = false;
            for (String url : cdnUrls(b.fileId(), b.fileName())) {
                try {
                    http.download(url, b.dest(), b.sha1());
                    System.out.println("  " + b.fileName() + ": downloaded from the CurseForge CDN (author blocks API downloads)");
                    ok = true;
                    break;
                } catch (IOException e) {
                    System.out.println("  Warning: CDN download " + url + " failed: " + e.getMessage());
                }
            }
            if (!ok) left.add(b);
        }
        return left;
    }

    static List<String> cdnUrls(long fileId, String fileName) {
        String path = "/files/" + (fileId / 1000) + "/" + (fileId % 1000) + "/" + fileName;
        return List.of(Http.encodeFileName("https://edge.forgecdn.net" + path),
                Http.encodeFileName("https://mediafilez.forgecdn.net" + path));
    }

    /** blocked-mods folder first, then the Downloads folder (copied into blocked-mods for next time). */
    private boolean fromLocal(Blocked b) throws IOException {
        Path cached = cacheDir.resolve(b.fileName());
        if (Files.isRegularFile(cached)) {
            if (matches(cached, b.sha1())) {
                copy(cached, b.dest());
                System.out.println("  " + b.fileName() + ": from blocked-mods folder");
                return true;
            }
            System.out.println("  Warning: " + cached + " does not match CurseForge's SHA-1 for this file; ignoring it");
        }
        if (downloadsDir != null) {
            Path dl = downloadsDir.resolve(b.fileName());
            if (Files.isRegularFile(dl) && matches(dl, b.sha1())) {
                Files.createDirectories(cacheDir);
                copy(dl, cached);
                copy(dl, b.dest());
                System.out.println("  " + b.fileName() + ": from " + downloadsDir + " (saved to blocked-mods folder)");
                return true;
            }
        }
        return false;
    }

    private List<Blocked> fromModrinth(List<Blocked> blocked) {
        List<Blocked> left = new ArrayList<>();
        StringJoiner hashes = new StringJoiner(",", "[", "]");
        int n = 0;
        for (Blocked b : blocked) {
            if (b.sha1() != null) { hashes.add(Json.quote(b.sha1().toLowerCase())); n++; }
        }
        Map<String, Object> versions = null;
        if (n > 0) {
            try {
                versions = Json.obj(Json.parse(http.postJson(MODRINTH + "/version_files",
                        "{\"hashes\":" + hashes + ",\"algorithm\":\"sha1\"}")));
            } catch (IOException | IllegalArgumentException e) {
                System.out.println("  Warning: Modrinth lookup failed: " + e.getMessage());
            }
        }
        for (Blocked b : blocked) {
            String url = versions == null || b.sha1() == null ? null : fileUrl(versions.get(b.sha1().toLowerCase()), b.sha1());
            if (url == null) {
                left.add(b);
                continue;
            }
            try {
                http.download(url, b.dest(), b.sha1());
                System.out.println("  " + b.fileName() + ": identical file downloaded from Modrinth");
            } catch (IOException e) {
                System.out.println("  Warning: Modrinth download of " + b.fileName() + " failed: " + e.getMessage());
                left.add(b);
            }
        }
        return left;
    }

    /** The URL of the file in a Modrinth version whose SHA-1 equals {@code sha1}. */
    static String fileUrl(Object version, String sha1) {
        for (Object o : Json.arr(Json.obj(version) == null ? null : Json.obj(version).get("files"))) {
            Map<String, Object> f = Json.obj(o);
            if (sha1.equalsIgnoreCase(Json.str(Json.obj(f.get("hashes")), "sha1"))) return Json.str(f, "url");
        }
        return null;
    }

    /** True if the file's SHA-1 equals {@code sha1}; with no known hash, any file of that name is accepted. */
    static boolean matches(Path file, String sha1) throws IOException {
        if (sha1 == null) return true;
        return sha1.equalsIgnoreCase(sha1Of(file));
    }

    static String sha1Of(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) md.update(buf, 0, r);
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void copy(Path from, Path to) throws IOException {
        Files.createDirectories(to.toAbsolutePath().getParent());
        Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING);
    }

    /** The user's Downloads folder, if there is one. */
    static Path defaultDownloads() {
        String home = System.getProperty("user.home");
        if (home == null) return null;
        Path p = Path.of(home, "Downloads");
        return Files.isDirectory(p) ? p : null;
    }
}
