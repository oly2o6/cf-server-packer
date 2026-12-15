package cfpacker;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/** The few CurseForge API (api.curseforge.com/v1) calls the packer needs. */
public final class CurseForge {
    public static final String BASE = "https://api.curseforge.com/v1";
    public static final int GAME_MINECRAFT = 432;
    public static final int CLASS_MODPACK = 4471;
    public static final int CLASS_MOD = 6;
    public static final int CLASS_RESOURCE_PACK = 12;
    public static final int CLASS_SHADER = 6552;
    public static final int CLASS_DATA_PACK = 6945;

    private final Http http;
    private final String apiKey;

    public CurseForge(Http http, String apiKey) {
        this.http = http;
        this.apiKey = apiKey;
    }

    private Object get(String path) {
        try {
            return Json.obj(Json.parse(http.getText(BASE + path, "x-api-key", apiKey))).get("data");
        } catch (IOException e) {
            throw apiError(e);
        }
    }

    private Object post(String path, String body) {
        try {
            return Json.obj(Json.parse(http.postJson(BASE + path, body, "x-api-key", apiKey))).get("data");
        } catch (IOException e) {
            throw apiError(e);
        }
    }

    private static PackException apiError(IOException e) {
        if (e instanceof Http.StatusException se && (se.status == 401 || se.status == 403)) {
            return new PackException(PackException.REMOTE,
                    "CurseForge rejected the API key (HTTP " + se.status + "). Check --api-key / CURSEFORGE_API_KEY.", e);
        }
        return new PackException(PackException.REMOTE, "CurseForge API request failed: " + e.getMessage(), e);
    }

    /** Resolves a modpack slug to its project id. */
    public long findModpackBySlug(String slug) {
        String q = "/mods/search?gameId=" + GAME_MINECRAFT + "&classId=" + CLASS_MODPACK + "&slug="
                + URLEncoder.encode(slug, StandardCharsets.UTF_8);
        for (Object o : Json.arr(get(q))) {
            Map<String, Object> m = Json.obj(o);
            if (slug.equalsIgnoreCase(Json.str(m, "slug"))) return Json.num(m, "id", -1);
        }
        throw new PackException(PackException.REMOTE, "No CurseForge modpack found with slug '" + slug + "'");
    }

    public Map<String, Object> getMod(long modId) {
        Map<String, Object> m = Json.obj(get("/mods/" + modId));
        if (m == null) throw new PackException(PackException.REMOTE, "Project " + modId + " not found");
        return m;
    }

    /** The project's long description (HTML). */
    public String getDescription(long modId) {
        Object d = get("/mods/" + modId + "/description");
        return d == null ? "" : d.toString();
    }

    public Map<String, Object> getFile(long modId, long fileId) {
        Map<String, Object> f = Json.obj(get("/mods/" + modId + "/files/" + fileId));
        if (f == null) throw new PackException(PackException.REMOTE, "File " + fileId + " of project " + modId + " not found");
        return f;
    }

    /** All files of a project, following pagination. */
    public List<Map<String, Object>> listFiles(long modId) {
        List<Map<String, Object>> all = new ArrayList<>();
        int index = 0;
        final int pageSize = 50;
        while (true) {
            String raw;
            try {
                raw = http.getText(BASE + "/mods/" + modId + "/files?index=" + index + "&pageSize=" + pageSize,
                        "x-api-key", apiKey);
            } catch (IOException e) {
                throw apiError(e);
            }
            Map<String, Object> resp = Json.obj(Json.parse(raw));
            List<Object> data = Json.arr(resp.get("data"));
            for (Object o : data) all.add(Json.obj(o));
            long total = Json.num(Json.obj(resp.get("pagination")), "totalCount", 0);
            index += data.size();
            // the API refuses index + pageSize > 10000
            if (data.isEmpty() || index >= total || index + pageSize > 10000) break;
        }
        return all;
    }

    /** Newest non-server-pack Release by fileDate, else newest beta/alpha. */
    public static Map<String, Object> pickFile(List<Map<String, Object>> files) {
        Map<String, Object> bestRelease = null, bestAny = null;
        for (Map<String, Object> f : files) {
            if (Json.bool(f, "isServerPack", false)) continue;
            if (bestAny == null || newer(f, bestAny)) bestAny = f;
            if (Json.num(f, "releaseType", 0) == 1 && (bestRelease == null || newer(f, bestRelease))) bestRelease = f;
        }
        return bestRelease != null ? bestRelease : bestAny;
    }

    private static boolean newer(Map<String, Object> a, Map<String, Object> b) {
        return date(a).isAfter(date(b));
    }

    private static Instant date(Map<String, Object> f) {
        try {
            return Instant.parse(Json.str(f, "fileDate"));
        } catch (RuntimeException e) {
            return Instant.EPOCH;
        }
    }

    /** POST /mods/files: file id -> file object. Batched to keep requests small. */
    public Map<Long, Map<String, Object>> getFiles(List<Long> fileIds) {
        Map<Long, Map<String, Object>> out = new HashMap<>();
        for (List<Long> batch : batches(fileIds)) {
            for (Object o : Json.arr(post("/mods/files", "{\"fileIds\":" + ids(batch) + "}"))) {
                Map<String, Object> f = Json.obj(o);
                out.put(Json.num(f, "id", -1), f);
            }
        }
        return out;
    }

    /** POST /mods: project id -> project object. */
    public Map<Long, Map<String, Object>> getMods(List<Long> modIds) {
        Map<Long, Map<String, Object>> out = new HashMap<>();
        for (List<Long> batch : batches(modIds)) {
            for (Object o : Json.arr(post("/mods", "{\"modIds\":" + ids(batch) + ",\"filterPcOnly\":false}"))) {
                Map<String, Object> m = Json.obj(o);
                out.put(Json.num(m, "id", -1), m);
            }
        }
        return out;
    }

    private static List<List<Long>> batches(List<Long> ids) {
        List<List<Long>> out = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += 500) out.add(ids.subList(i, Math.min(ids.size(), i + 500)));
        return out;
    }

    private static String ids(List<Long> ids) {
        StringJoiner j = new StringJoiner(",", "[", "]");
        for (Long id : ids) j.add(Long.toString(id));
        return j.toString();
    }

    /** The SHA-1 (hash algo 1) of a file object, or null. */
    public static String sha1(Map<String, Object> file) {
        for (Object o : Json.arr(file.get("hashes"))) {
            Map<String, Object> h = Json.obj(o);
            if (Json.num(h, "algo", 0) == 1) return Json.str(h, "value");
        }
        return null;
    }
}
