package cfpacker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What a run has finished, saved as progress.json in its work folder so that --resume can
 * continue after a failure without downloading the pack again (which would undo fixes made
 * by hand in the server folder).
 */
final class Progress {
    static final String FILE = "progress.json";

    /** The server folder is assembled (downloads, overrides). */
    static final String ASSEMBLED = "assembled";
    /** Loader installer, start.sh, jvm_args.txt and eula.txt are written too. */
    static final String SERVER_FILES = "server-files";

    long projectId;
    long fileId;
    String stage = ASSEMBLED;
    /** Blocked files that were still missing (dest relative to the server folder). */
    final List<BlockedMods.Blocked> missingBlocked = new ArrayList<>();
    /** Manifest entries whose file no longer exists on CurseForge. */
    final List<String> missingGone = new ArrayList<>();

    void save(Path work, Path server) throws IOException {
        StringBuilder b = new StringBuilder("{\n");
        b.append("  \"projectId\": ").append(projectId).append(",\n");
        b.append("  \"fileId\": ").append(fileId).append(",\n");
        b.append("  \"stage\": ").append(Json.quote(stage)).append(",\n");
        b.append("  \"missingBlocked\": [");
        for (int i = 0; i < missingBlocked.size(); i++) {
            BlockedMods.Blocked m = missingBlocked.get(i);
            b.append(i == 0 ? "\n" : ",\n").append("    {\"modName\": ").append(Json.quote(m.modName()))
                    .append(", \"fileName\": ").append(Json.quote(m.fileName()))
                    .append(", \"fileId\": ").append(m.fileId())
                    .append(", \"sha1\": ").append(m.sha1() == null ? "null" : Json.quote(m.sha1()))
                    .append(", \"dest\": ").append(Json.quote(server.relativize(m.dest()).toString().replace('\\', '/')))
                    .append(", \"pageUrl\": ").append(Json.quote(m.pageUrl())).append('}');
        }
        b.append(missingBlocked.isEmpty() ? "],\n" : "\n  ],\n");
        b.append("  \"missingGone\": [");
        for (int i = 0; i < missingGone.size(); i++) b.append(i == 0 ? "" : ", ").append(Json.quote(missingGone.get(i)));
        b.append("]\n}\n");
        Files.writeString(work.resolve(FILE), b.toString(), StandardCharsets.UTF_8);
    }

    /** The progress saved in {@code work}, or null if there is none or it can't be read. */
    static Progress load(Path work, Path server) {
        Path f = work.resolve(FILE);
        if (!Files.isRegularFile(f) || !Files.isDirectory(server)) return null;
        try {
            Map<String, Object> m = Json.obj(Json.parse(Files.readString(f, StandardCharsets.UTF_8)));
            Progress p = new Progress();
            p.projectId = Json.num(m, "projectId", 0);
            p.fileId = Json.num(m, "fileId", 0);
            p.stage = Json.str(m, "stage");
            if (p.fileId <= 0 || p.stage == null) return null;
            for (Object o : Json.arr(m.get("missingBlocked"))) {
                Map<String, Object> e = Json.obj(o);
                p.missingBlocked.add(new BlockedMods.Blocked(Json.str(e, "modName"), Json.str(e, "fileName"),
                        Json.num(e, "fileId", 0), Json.str(e, "sha1"), server.resolve(Json.str(e, "dest")), Json.str(e, "pageUrl")));
            }
            for (Object o : Json.arr(m.get("missingGone"))) p.missingGone.add(String.valueOf(o));
            return p;
        } catch (IOException | RuntimeException e) {
            System.out.println("Warning: cannot read " + f + " (" + e.getMessage() + ")");
            return null;
        }
    }
}
