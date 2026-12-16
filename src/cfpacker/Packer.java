package cfpacker;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Runs the whole pipeline: resolve, download, assemble, prune, test, zip. */
final class Packer {
    private final Main.Options o;
    private final Http http = new Http();
    private final CurseForge cf;
    private final List<String> missing = Collections.synchronizedList(new ArrayList<>());

    Packer(Main.Options o) {
        this.o = o;
        this.cf = new CurseForge(http, o.apiKey, o.apiKeySource, o.apiKeyNote);
    }

    /** A parsed command-line modpack reference. */
    record Target(String slug, Long projectId, Long fileId) {}

    static Target parseTarget(String in) {
        String s = in.strip();
        if (s.matches("\\d+")) return new Target(null, Long.parseLong(s), null);
        if (!s.contains("/") && s.matches("[A-Za-z0-9_-]+")) return new Target(s.toLowerCase(), null, null);
        if (!s.matches("(?i)^https?://.*")) s = "https://" + s;
        String path;
        try {
            path = URI.create(s).getPath();
        } catch (IllegalArgumentException e) {
            throw new PackException(PackException.USAGE, "Not a valid link: " + in);
        }
        List<String> seg = new ArrayList<>();
        for (String p : path.split("/")) if (!p.isEmpty()) seg.add(p);
        int i = seg.indexOf("modpacks");
        if (i < 0 || i + 1 >= seg.size()) {
            throw new PackException(PackException.USAGE,
                    "Not a CurseForge modpack link (expected .../minecraft/modpacks/<slug>): " + in);
        }
        String slug = seg.get(i + 1).toLowerCase();
        Long fileId = null;
        if (i + 3 < seg.size() && (seg.get(i + 2).equals("files") || seg.get(i + 2).equals("download"))
                && seg.get(i + 3).matches("\\d+")) {
            fileId = Long.parseLong(seg.get(i + 3));
        }
        return new Target(slug, null, fileId);
    }

    void run() throws Exception {
        ClientOnly clientOnly = ClientOnly.fetchOrLoad(http, o.clientOnlyUrl, o.clientOnly);

        // 1. resolve the project
        Target t = parseTarget(o.modpack);
        long modId = t.projectId() != null ? t.projectId() : cf.findModpackBySlug(t.slug());
        Map<String, Object> mod = cf.getMod(modId);
        String packName = Json.str(mod, "name");
        if (Json.num(mod, "classId", CurseForge.CLASS_MODPACK) != CurseForge.CLASS_MODPACK) {
            throw new PackException(PackException.USAGE, "Project " + modId + " (" + packName + ") is not a modpack");
        }
        System.out.println("Modpack: " + packName + " (project " + modId + ")");

        // 2. pick the file
        Map<String, Object> file;
        if (t.fileId() != null) {
            file = cf.getFile(modId, t.fileId());
            if (Json.bool(file, "isServerPack", false)) {
                long parent = Json.num(file, "parentProjectFileId", 0);
                if (parent <= 0) throw new PackException(PackException.REMOTE, "File " + t.fileId() + " is a server pack with no parent client file");
                System.out.println("File " + t.fileId() + " is a server pack; using its client file " + parent);
                file = cf.getFile(modId, parent);
            }
        } else {
            file = CurseForge.pickFile(cf.listFiles(modId));
            if (file == null) throw new PackException(PackException.REMOTE, "Modpack has no files");
        }
        long fileId = Json.num(file, "id", 0);
        long serverPackId = Json.num(file, "serverPackFileId", 0);
        System.out.println("File: " + Json.str(file, "displayName") + " (id " + fileId + ", " + releaseType(file)
                + ", " + Json.str(file, "fileDate") + ")" + (serverPackId > 0 ? ", server pack " + serverPackId : ", no server pack"));

        Path work = o.workDir.toAbsolutePath().resolve(sanitize(t.slug() != null ? t.slug() : Json.str(mod, "slug")) + "-" + fileId);
        Path downloads = work.resolve("downloads");
        Path server = work.resolve("server");
        Files2.deleteTree(work);
        Files.createDirectories(downloads);
        Files.createDirectories(server);

        Path clientZip = downloads.resolve("client.zip");
        downloadProjectFile(mod, file, clientZip, "client pack");
        String manifestText = Files2.readEntry(clientZip, "manifest.json");
        if (manifestText == null) throw new PackException(PackException.REMOTE, "The client pack has no manifest.json");
        Map<String, Object> manifest = Json.obj(Json.parse(manifestText));
        Loader loader = Loader.fromManifest(manifest);
        int javaNeeded = Loader.requiredJava(loader.mcVersion);
        System.out.println("Minecraft " + loader.mcVersion + ", " + loader.displayName() + ", needs Java " + javaNeeded);

        // check the boot-test environment before the heavy downloads
        Env.Bash bash = Env.findBash(o.bash);
        Path java = Env.checkJava(o.java, javaNeeded, loader.mcVersion);
        System.out.println("Boot test will use bash " + bash.path() + " (" + bash.kind() + ") and Java " + java);

        // 3. assemble the server folder
        Map<String, Object> cfManifest = null;
        Path cfZip = null;
        String overridesPrefix = null;
        if (serverPackId > 0) {
            Map<String, Object> sp = cf.getFile(modId, serverPackId);
            Path spZip = downloads.resolve("server.zip");
            downloadProjectFile(mod, sp, spZip, "server pack");
            String top = Files2.commonTopFolder(spZip);
            String spManifestText = Files2.readEntry(spZip, top + "manifest.json");
            Map<String, Object> spManifest = null;
            if (spManifestText != null) {
                try {
                    spManifest = Json.obj(Json.parse(spManifestText));
                } catch (IllegalArgumentException e) {
                    System.out.println("Warning: server pack manifest.json is not valid JSON; treating it as a plain server folder");
                }
            }
            if (isCurseForgeManifest(spManifest)) {
                System.out.println("Server pack is in CurseForge format (manifest + overrides)");
                cfManifest = spManifest;
                cfZip = spZip;
                overridesPrefix = top + overridesFolder(spManifest) + "/";
            } else {
                int n = Files2.extract(spZip, top, server);
                System.out.println("Extracted server pack: " + n + " files");
            }
        } else {
            cfManifest = manifest;
            cfZip = clientZip;
            overridesPrefix = overridesFolder(manifest) + "/";
        }
        if (cfManifest != null) {
            int n = Files2.extract(cfZip, overridesPrefix, server);
            System.out.println("Copied overrides: " + n + " files");
            downloadManifestFiles(cfManifest, server, clientOnly);
        }

        // 4. clientonly removal (jars from the server pack or overrides)
        for (Path jar : Files2.listFiles(server.resolve("mods"))) {
            String m = clientOnly.match(jar.getFileName().toString());
            if (m != null) {
                Files.delete(jar);
                System.out.println("Removed client-only mod " + jar.getFileName() + " (matches '" + m + "')");
            }
        }

        // 5. strip client-only content
        List<String> strip = new ArrayList<>(List.of("resourcepacks", "shaderpacks", "options.txt"));
        for (String p : clientOnly.removePaths()) if (!strip.contains(p)) strip.add(p);
        Path root = server.toAbsolutePath().normalize();
        for (String p : strip) {
            Path x = root.resolve(p).normalize();
            if (!x.startsWith(root) || x.equals(root)) continue;
            if (Files.exists(x, LinkOption.NOFOLLOW_LINKS)) {
                boolean dir = Files.isDirectory(x, LinkOption.NOFOLLOW_LINKS);
                Files2.deleteTree(x);
                System.out.println("Removed " + p + (dir ? "/" : ""));
            }
        }

        if (!missing.isEmpty()) {
            System.err.println();
            System.err.println(missing.size() + " required file(s) could not be downloaded:");
            for (String m : missing) System.err.println("  - " + m);
            if (!o.allowMissing) {
                throw new PackException(PackException.MISSING_FILES, missing.size()
                        + " required file(s) could not be downloaded (listed above). Download each from its link in a browser "
                        + "and put it in " + o.blockedDir.toAbsolutePath() + " (or leave it in your Downloads folder), then rerun; "
                        + "it is reused for every later pack. Or add client-only ones to the clientonly file, "
                        + "or rerun with --allow-missing to pack without them. Nothing was zipped.");
            }
            System.err.println("Continuing without them (--allow-missing).");
        }

        // 6. loader files and scripts
        String version = packVersion(manifest, file, packName);
        loader.downloadServerFiles(http, server);
        loader.writeScripts(server, o.memory, packName + " " + version);
        System.out.println("Wrote start.sh, jvm_args.txt (" + o.memory + "), eula.txt; added " + loader.displayName() + " server files");

        // 6b. every file and folder name may only use Files2.ALLOWED
        List<String> badNames = Files2.badNames(server);
        if (!badNames.isEmpty()) {
            StringBuilder b = new StringBuilder(badNames.size() + " file or folder name(s) contain characters other than "
                    + Files2.ALLOWED + ". The build was stopped before the boot test. Rename or remove:");
            for (String p : badNames) b.append("\n  - ").append(p).append("   [").append(Files2.badChars(p)).append("]");
            b.append("\nPaths are relative to the server folder; a folder listed here is reported once, not its contents. "
                    + "Nothing was zipped.");
            throw new PackException(PackException.BAD_NAMES, b.toString());
        }
        System.out.println("Name check passed: every file and folder name uses only " + Files2.ALLOWED);

        // 7. boot test on a copy
        Path testDir = work.resolve("boot-test");
        BootTest.run(server, testDir, bash, java, o.testTimeout, work.resolve("boot-test.log"), o.verbose);
        Files2.deleteTree(testDir);

        // 8. zip
        Path zip = o.output.toAbsolutePath().resolve(sanitize(packName) + "_" + sanitize(version) + ".zip");
        Zipper.zip(server, zip);
        System.out.println("Created " + zip + " (" + (Files.size(zip) / 1024 / 1024) + " MB)");
        Path payload = Payload.write(http, cf, mod, file, o.output.toAbsolutePath(), sanitize(packName) + "_payload");
        System.out.println("Created " + payload + " (resource library fields and icon)");

        if (!o.keepWork) {
            Files2.deleteTree(work);
            try (var s = Files.list(o.workDir)) {
                if (s.findAny().isEmpty()) Files.delete(o.workDir);
            } catch (IOException ignored) {
                // leave it
            }
        } else {
            System.out.println("Work folder kept: " + work);
        }
    }

    /**
     * Manifest version; else the file's display name without ".zip" and without a leading copy
     * of the pack name; else the file id.
     */
    static String packVersion(Map<String, Object> manifest, Map<String, Object> file, String packName) {
        String v = Json.str(manifest, "version");
        if (v != null && !v.isBlank()) return v.strip();
        String d = Json.str(file, "displayName");
        d = d == null ? "" : d.strip().replaceFirst("(?i)\\.zip$", "").strip();
        String pn = Json.str(manifest, "name");
        for (String n : new String[] {packName, pn}) {
            if (n != null && !n.isBlank() && d.toLowerCase().startsWith(n.strip().toLowerCase())) {
                d = d.substring(n.strip().length()).replaceFirst("^[\\s\\-_:]+", "").strip();
            }
        }
        return sanitize(d).equals("unknown") ? Long.toString(Json.num(file, "id", 0)) : d;
    }

    /**
     * A CurseForge modpack manifest, as opposed to some other manifest.json a server pack may
     * carry (e.g. a plain list of file paths).
     */
    static boolean isCurseForgeManifest(Map<String, Object> m) {
        if (m == null || !(m.get("files") instanceof List)) return false;
        if ("minecraftModpack".equalsIgnoreCase(Json.str(m, "manifestType"))) return true;
        List<Object> files = Json.arr(m.get("files"));
        if (files.isEmpty()) return false;
        for (Object f : files) {
            Map<String, Object> e = Json.obj(f);
            if (e == null || Json.num(e, "fileID", -1) <= 0 || Json.num(e, "projectID", -1) <= 0) return false;
        }
        return true;
    }

    private static String releaseType(Map<String, Object> f) {
        long r = Json.num(f, "releaseType", 0);
        return r == 1 ? "release" : r == 2 ? "beta" : r == 3 ? "alpha" : "type " + r;
    }

    private static String overridesFolder(Map<String, Object> manifest) {
        String o = Json.str(manifest, "overrides");
        return o == null || o.isBlank() ? "overrides" : o.replace('\\', '/').replaceAll("^/+|/+$", "");
    }

    private void downloadProjectFile(Map<String, Object> mod, Map<String, Object> f, Path dest, String what) throws IOException {
        String url = Json.str(f, "downloadUrl");
        if (url == null) {
            // third-party downloads disabled for the pack itself: same chain as blocked mods
            String fileName = Json.str(f, "fileName");
            long id = Json.num(f, "id", 0);
            String page = "https://www.curseforge.com/minecraft/" + slugPath(mod) + "/files/" + id;
            System.out.println("The " + what + " " + fileName + " is blocked from API download (the author disabled "
                    + "third-party downloads)");
            BlockedMods bm = new BlockedMods(http, o.blockedDir.toAbsolutePath(), o.downloadsDir, !o.noCdn);
            List<BlockedMods.Blocked> left = bm.resolve(List.of(
                    new BlockedMods.Blocked(Json.str(mod, "name") + " (" + what + ")", fileName, id, CurseForge.sha1(f), dest, page)));
            if (!left.isEmpty()) {
                throw new PackException(PackException.MISSING_FILES, "Could not get the " + what + " " + fileName
                        + ". Download it in a browser from " + page + " and put it in " + o.blockedDir.toAbsolutePath()
                        + " (or leave it in your Downloads folder), then rerun.");
            }
            return;
        }
        System.out.println("Downloading " + what + " " + Json.str(f, "fileName") + " ...");
        try {
            http.download(Http.encodeFileName(url), dest, CurseForge.sha1(f));
        } catch (IOException e) {
            throw new PackException(PackException.REMOTE, "Could not download the " + what + ": " + e.getMessage(), e);
        }
    }

    /** Downloads every required manifest entry the way a CurseForge launcher does. */
    private void downloadManifestFiles(Map<String, Object> manifest, Path server, ClientOnly clientOnly) throws Exception {
        List<Map<String, Object>> entries = new ArrayList<>();
        int optional = 0;
        for (Object e : Json.arr(manifest.get("files"))) {
            Map<String, Object> m = Json.obj(e);
            if (m == null || Json.num(m, "fileID", -1) <= 0 || Json.num(m, "projectID", -1) <= 0) {
                System.out.println("Warning: ignoring malformed manifest entry " + e);
                continue;
            }
            if (Json.bool(m, "required", true)) entries.add(m);
            else optional++;
        }
        LinkedHashSet<Long> fileIds = new LinkedHashSet<>(), modIds = new LinkedHashSet<>();
        for (Map<String, Object> m : entries) {
            fileIds.add(Json.num(m, "fileID", -1));
            modIds.add(Json.num(m, "projectID", -1));
        }
        System.out.println("Manifest lists " + (entries.size() + optional) + " files (" + optional + " optional, skipped)");
        Map<Long, Map<String, Object>> files = cf.getFiles(new ArrayList<>(fileIds));
        Map<Long, Map<String, Object>> mods = cf.getMods(new ArrayList<>(modIds));

        record Job(String name, String url, Path dest, String sha1) {}
        List<Job> jobs = new ArrayList<>();
        List<BlockedMods.Blocked> blocked = new ArrayList<>();
        int skippedPacks = 0, skippedClient = 0;
        for (long fid : fileIds) {
            Map<String, Object> f = files.get(fid);
            if (f == null) {
                missing.add("file " + fid + " no longer exists on CurseForge");
                continue;
            }
            Map<String, Object> mod = mods.get(Json.num(f, "modId", -1));
            String modName = mod == null ? "project " + Json.num(f, "modId", -1) : Json.str(mod, "name");
            String fileName = Json.str(f, "fileName");
            long classId = mod == null ? CurseForge.CLASS_MOD : Json.num(mod, "classId", CurseForge.CLASS_MOD);
            if (classId == CurseForge.CLASS_RESOURCE_PACK || classId == CurseForge.CLASS_SHADER) {
                skippedPacks++;
                continue;
            }
            String folder = "mods";
            if (classId == CurseForge.CLASS_DATA_PACK) {
                folder = "datapacks";
            } else if (classId != CurseForge.CLASS_MOD) {
                System.out.println("Warning: " + modName + " (" + fileName + ") has CurseForge class " + classId
                        + "; putting it in mods/");
            }
            if (folder.equals("mods")) {
                String match = clientOnly.match(fileName);
                if (match != null) {
                    skippedClient++;
                    System.out.println("Skipping client-only " + fileName + " (matches '" + match + "')");
                    continue;
                }
            }
            String url = Json.str(f, "downloadUrl");
            Path dest = server.resolve(folder).resolve(fileName);
            if (url == null) {
                blocked.add(new BlockedMods.Blocked(modName, fileName, fid, CurseForge.sha1(f), dest,
                        "https://www.curseforge.com/minecraft/" + (mod == null ? "mc-mods/" + Json.num(f, "modId", -1) : slugPath(mod))
                                + "/download/" + fid));
                continue;
            }
            jobs.add(new Job(fileName, Http.encodeFileName(url), dest, CurseForge.sha1(f)));
        }
        System.out.println("Downloading " + jobs.size() + " files (skipped " + skippedPacks + " resource/shader packs, "
                + skippedClient + " client-only) with " + o.threads + " threads ...");

        ExecutorService pool = Executors.newFixedThreadPool(o.threads);
        AtomicInteger doneCount = new AtomicInteger();
        List<String> failed = Collections.synchronizedList(new ArrayList<>());
        try {
            List<Future<?>> fs = new ArrayList<>();
            for (Job j : jobs) {
                fs.add(pool.submit(() -> {
                    try {
                        http.download(j.url(), j.dest(), j.sha1());
                        int n = doneCount.incrementAndGet();
                        if (n % 25 == 0 || n == jobs.size()) System.out.println("  " + n + "/" + jobs.size() + " downloaded");
                    } catch (IOException e) {
                        failed.add(j.name() + ": " + e.getMessage());
                    }
                }));
            }
            for (Future<?> f : fs) f.get();
        } finally {
            pool.shutdownNow();
        }
        if (!failed.isEmpty()) {
            StringBuilder b = new StringBuilder(failed.size() + " download(s) failed after retries:");
            for (String f : failed) b.append("\n  - ").append(f);
            throw new PackException(PackException.REMOTE, b.toString());
        }

        BlockedMods bm = new BlockedMods(http, o.blockedDir.toAbsolutePath(), o.downloadsDir, !o.noCdn);
        for (BlockedMods.Blocked b : bm.resolve(blocked)) {
            missing.add(b.modName() + "\n      file:     " + b.fileName()
                    + "\n      download: " + b.pageUrl());
        }
    }

    private static String slugPath(Map<String, Object> mod) {
        String url = Json.str(Json.obj(mod.get("links")), "websiteUrl");
        if (url != null) {
            Matcher m = Pattern.compile("/minecraft/(.+)$").matcher(url);
            if (m.find()) return m.group(1);
        }
        return "mc-mods/" + Json.str(mod, "slug");
    }

    /** Zip-name part: whitespace to hyphens, only [A-Za-z0-9._-] kept. */
    static String sanitize(String s) {
        if (s == null) return "unknown";
        String r = s.strip().replaceAll("\\s+", "-").replaceAll("[^A-Za-z0-9._-]", "")
                .replaceAll("-{2,}", "-").replaceAll("^[-.]+|[-.]+$", "");
        return r.isEmpty() ? "unknown" : r;
    }
}
