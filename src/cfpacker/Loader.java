package cfpacker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Mod loader detection, the pack-time loader install, and the generated start.sh / start.bat. */
public final class Loader {
    public enum Type { FORGE, NEOFORGE, FABRIC, QUILT }

    public final Type type;
    public final String version;   // loader version, without the Minecraft prefix
    public final String mcVersion;

    private Loader(Type type, String version, String mcVersion) {
        this.type = type;
        this.version = version;
        this.mcVersion = mcVersion;
    }

    public String displayName() {
        return switch (type) {
            case FORGE -> "Forge";
            case NEOFORGE -> "NeoForge";
            case FABRIC -> "Fabric";
            case QUILT -> "Quilt";
        } + " " + version;
    }

    /** Reads minecraft.version and the primary modLoaders[] id from a CurseForge manifest. */
    public static Loader fromManifest(Map<String, Object> manifest) {
        Map<String, Object> mc = Json.obj(manifest.get("minecraft"));
        String mcVersion = Json.str(mc, "version");
        if (mcVersion == null || mcVersion.isBlank()) {
            throw new PackException(PackException.REMOTE, "manifest.json has no minecraft.version");
        }
        String id = null;
        for (Object o : Json.arr(mc.get("modLoaders"))) {
            Map<String, Object> l = Json.obj(o);
            if (id == null || Json.bool(l, "primary", false)) id = Json.str(l, "id");
            if (Json.bool(l, "primary", false)) break;
        }
        if (id == null) throw new PackException(PackException.REMOTE, "manifest.json lists no mod loader (vanilla packs are not supported)");
        int dash = id.indexOf('-');
        if (dash < 0) throw new PackException(PackException.REMOTE, "Unrecognised mod loader id '" + id + "'");
        String kind = id.substring(0, dash).toLowerCase();
        String ver = id.substring(dash + 1);
        if (ver.startsWith(mcVersion + "-")) ver = ver.substring(mcVersion.length() + 1);
        Type t = switch (kind) {
            case "forge" -> Type.FORGE;
            case "neoforge" -> Type.NEOFORGE;
            case "fabric" -> Type.FABRIC;
            case "quilt" -> Type.QUILT;
            default -> throw new PackException(PackException.REMOTE, "Unsupported mod loader '" + id + "'");
        };
        return new Loader(t, ver, mcVersion);
    }

    /** Minecraft version as comparable ints, e.g. "1.20.1" -> [1,20,1]. */
    static int[] mcParts(String v) {
        Matcher m = Pattern.compile("^(\\d+)\\.(\\d+)(?:\\.(\\d+))?").matcher(v);
        if (!m.find()) return new int[] {0, 0, 0};
        return new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                m.group(3) == null ? 0 : Integer.parseInt(m.group(3))};
    }

    static int compareMc(String a, String b) {
        int[] x = mcParts(a), y = mcParts(b);
        for (int i = 0; i < 3; i++) if (x[i] != y[i]) return Integer.compare(x[i], y[i]);
        return 0;
    }

    /** Java major version the Minecraft version needs. */
    public static int requiredJava(String mc) {
        int[] p = mcParts(mc);
        if (p[0] >= 26) return 25;               // year-based versions (26.x+) need Java 25
        if (compareMc(mc, "1.17") < 0) return 8;
        if (compareMc(mc, "1.20.4") <= 0) return 17;
        return 21;
    }

    private String neoArtifact() {
        return mcVersion.equals("1.20.1") ? "forge" : "neoforge";
    }

    /** Where modern Forge/NeoForge installers put the launch arguments (unix_args.txt; win_args.txt beside it). */
    private String argsFile() {
        if (type == Type.FORGE) return "libraries/net/minecraftforge/forge/" + mcVersion + "-" + version + "/unix_args.txt";
        if (neoArtifact().equals("forge")) return "libraries/net/neoforged/forge/" + mcVersion + "-" + version + "/unix_args.txt";
        return "libraries/net/neoforged/neoforge/" + version + "/unix_args.txt";
    }

    private static final Pattern LOADER_INSTALLER = Pattern.compile(
            "(?i)((neo)?forge|quilt|fabric)[-_.].*installer.*\\.jar|installer\\.jar|fabric-server.*launch.*\\.jar");

    /** A loader installer or Fabric launcher jar, by file name (server-folder root only). */
    static boolean isLoaderInstaller(String fileName) {
        return LOADER_INSTALLER.matcher(fileName).matches();
    }

    private static final String INSTALLER = "cfpacker-loader-installer.jar";
    /** Launch scripts the Forge/NeoForge installers write; start.sh/start.bat replace them. */
    private static final List<String> INSTALLER_SCRIPTS = List.of("run.sh", "run.bat", "user_jvm_args.txt");

    /**
     * Installs the loader into the server folder at pack time (libraries, the Minecraft server
     * jar, the loader's launch jar or args files), so the zip starts without any download or
     * first-run install. Runs the official installer with the given Java, then deletes it.
     */
    public void install(Http http, Path serverDir, Path java, boolean verbose) throws IOException {
        // a server pack may ship its own installer or launcher (ATM10: neoforge-21.1.268-installer.jar);
        // the install below replaces it
        try (var s = Files.list(serverDir)) {
            for (Path p : s.filter(Files::isRegularFile).toList()) {
                String n = p.getFileName().toString();
                if (isLoaderInstaller(n)) {
                    Files.delete(p);
                    System.out.println("Removed the server pack's own loader file " + n);
                } else if (n.toLowerCase().matches(".*\\.(sh|bat)")) {
                    // start.sh / start.bat written below are the only start scripts in the zip
                    Files.delete(p);
                    System.out.println("Removed the server pack's own script " + n);
                }
            }
        }
        Path installer = serverDir.resolve(INSTALLER);
        List<String> args = new ArrayList<>(List.of(java.toString(), "-jar", INSTALLER));
        switch (type) {
            case FORGE -> {
                String base = "https://maven.minecraftforge.net/net/minecraftforge/forge/";
                // old (1.7-1.9) artifacts carry the MC version again as a suffix
                List<String> candidates = List.of(mcVersion + "-" + version, mcVersion + "-" + version + "-" + mcVersion);
                IOException last = null;
                for (String v : candidates) {
                    try {
                        http.download(base + v + "/forge-" + v + "-installer.jar", installer, null);
                        last = null;
                        break;
                    } catch (Http.StatusException e) {
                        last = e;
                    }
                }
                if (last != null) throw last;
                args.add("--installServer");
            }
            case NEOFORGE -> {
                String a = neoArtifact();
                String v = a.equals("forge") ? mcVersion + "-" + version : version;
                http.download("https://maven.neoforged.net/releases/net/neoforged/" + a + "/" + v + "/" + a + "-" + v
                        + "-installer.jar", installer, null);
                args.add("--installServer");
            }
            case FABRIC -> {
                String v = null;
                for (Object o : Json.arr(Json.parse(http.getText("https://meta.fabricmc.net/v2/versions/installer")))) {
                    Map<String, Object> m = Json.obj(o);
                    if (Json.bool(m, "stable", false)) { v = Json.str(m, "version"); break; }
                }
                if (v == null) throw new IOException("No stable Fabric installer version found");
                http.download("https://maven.fabricmc.net/net/fabricmc/fabric-installer/" + v + "/fabric-installer-" + v + ".jar",
                        installer, null);
                args.addAll(List.of("server", "-dir", ".", "-mcversion", mcVersion, "-loader", version, "-downloadMinecraft"));
            }
            case QUILT -> {
                String base = "https://maven.quiltmc.org/repository/release/org/quiltmc/quilt-installer/";
                Matcher m = Pattern.compile("<release>([^<]+)</release>").matcher(http.getText(base + "maven-metadata.xml"));
                if (!m.find()) throw new IOException("Cannot read the latest Quilt installer version");
                String v = m.group(1).strip();
                http.download(base + v + "/quilt-installer-" + v + ".jar", installer, null);
                args.addAll(List.of("install", "server", mcVersion, version, "--download-server", "--install-dir=."));
            }
        }

        List<String> before = new ArrayList<>();
        for (String n : INSTALLER_SCRIPTS) if (Files.exists(serverDir.resolve(n))) before.add(n);
        System.out.println("Installing " + displayName() + " for Minecraft " + mcVersion + " into the server folder ...");
        Path log = serverDir.resolveSibling("loader-install.log");
        Process p = new ProcessBuilder(args).directory(serverDir.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        boolean done;
        try {
            done = p.waitFor(20, TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while installing the loader");
        }
        List<String> out = Files.readAllLines(log, StandardCharsets.UTF_8);
        if (verbose) for (String line : out) System.out.println("  | " + line);
        if (!done) p.destroyForcibly();
        if (!done || p.exitValue() != 0) {
            StringBuilder b = new StringBuilder("The " + displayName() + " installer failed"
                    + (done ? " (exit code " + p.exitValue() + ")" : " (no result after 20 minutes)") + ". Its last lines:");
            for (String line : out.subList(Math.max(0, out.size() - 15), out.size())) b.append("\n  | ").append(line);
            b.append("\nFull output: ").append(log).append(". Nothing was zipped.");
            throw new PackException(PackException.REMOTE, b.toString());
        }

        // leave only what the server needs to start
        Files.deleteIfExists(installer);
        try (var s = Files.list(serverDir)) {
            for (Path f : s.filter(Files::isRegularFile).toList()) {
                String n = f.getFileName().toString();
                if (n.endsWith(".log") && n.toLowerCase().contains("installer")) Files.delete(f);
            }
        }
        for (String n : INSTALLER_SCRIPTS) if (!before.contains(n)) Files.deleteIfExists(serverDir.resolve(n));
        launch(serverDir);  // fails now, not at boot, if the install left nothing to launch
        System.out.println("Installed " + displayName() + " (libraries and the Minecraft server jar are in the server folder)");
    }

    /** How to launch the installed server: java args after the JVM flags, for start.sh and for start.bat. */
    private record Launch(String unix, String windows) {}

    private Launch launch(Path serverDir) throws IOException {
        if (type == Type.FABRIC || type == Type.QUILT) {
            String jar = type == Type.FABRIC ? "fabric-server-launch.jar" : "quilt-server-launch.jar";
            if (!Files.isRegularFile(serverDir.resolve(jar))) throw installedNothing(jar);
            return new Launch("-jar " + jar, "-jar " + jar);
        }
        String unix = argsFile();
        if (Files.isRegularFile(serverDir.resolve(unix))) {
            String win = unix.substring(0, unix.length() - "unix_args.txt".length()) + "win_args.txt";
            return new Launch("@" + unix, "@" + win);
        }
        // Forge before 1.17 (forge-<ver>.jar / -universal.jar) and 1.20.3+ (forge-<ver>-shim.jar)
        String best = null;
        try (var s = Files.list(serverDir)) {
            for (Path f : s.filter(Files::isRegularFile).toList()) {
                String n = f.getFileName().toString();
                if (!n.matches("(?i)(neo)?forge-.*\\.jar") || n.toLowerCase().contains("installer")) continue;
                if (best == null || n.contains("-shim") || (n.contains("universal") && !best.contains("-shim"))) best = n;
            }
        }
        if (best == null) throw installedNothing(unix + " or a forge-*.jar");
        return new Launch("-jar " + best, "-jar " + best);
    }

    private PackException installedNothing(String what) {
        return new PackException(PackException.REMOTE, "The " + displayName() + " installer finished but " + what
                + " is not in the server folder, so the server could not be started. Nothing was zipped.");
    }

    /** Writes start.sh (LF), start.bat (CRLF), jvm_args.txt and eula.txt for an installed loader. */
    public void writeScripts(Path serverDir, String memory, String packLabel) throws IOException {
        Launch l = launch(serverDir);
        int java = requiredJava(mcVersion);
        String about = "Minecraft " + mcVersion + ", " + displayName() + ". Needs Java " + java + ".";

        StringBuilder s = new StringBuilder();
        s.append("#!/usr/bin/env bash\n");
        s.append("# Generated by cf-server-packer for ").append(packLabel).append('\n');
        s.append("# ").append(about).append(" The loader is already installed.\n");
        s.append("# JVM flags (memory etc.) come from jvm_args.txt. To use a specific Java:\n");
        s.append("#   JAVA=/path/to/java").append(java).append("/bin/java bash start.sh\n");
        s.append("cd \"$(dirname \"$0\")\" || exit 1\n");
        s.append("JAVA=\"${JAVA:-java}\"\n");
        s.append("JVM_ARGS=\"$(grep -v '^[[:space:]]*#' jvm_args.txt 2>/dev/null | tr -d '\\r' | tr '\\n' ' ')\"\n");
        if (l.unix().startsWith("@")) {
            s.append("ARGS=\"").append(l.unix()).append("\"\n");
            s.append("# a Windows java.exe (run from Git Bash or WSL) needs the ;-separated classpath\n");
            s.append("case \"$JAVA\" in *.exe|*.EXE) ARGS=\"").append(l.windows()).append("\" ;; esac\n");
            s.append("exec \"$JAVA\" $JVM_ARGS \"$ARGS\" nogui \"$@\"\n");
        } else {
            s.append("exec \"$JAVA\" $JVM_ARGS ").append(l.unix()).append(" nogui \"$@\"\n");
        }
        Files.writeString(serverDir.resolve("start.sh"), s.toString(), StandardCharsets.UTF_8);

        String bat = String.join("\r\n",
                "@echo off",
                "rem Generated by cf-server-packer for " + packLabel.replace("%", "%%"),
                "rem " + about + " The loader is already installed.",
                "rem JVM flags (memory etc.) come from jvm_args.txt. To use a specific Java:",
                "rem   set JAVA=C:\\path\\to\\java" + java + "\\bin\\java.exe",
                "cd /d \"%~dp0\"",
                "if not defined JAVA set \"JAVA=java\"",
                "set \"JVM_ARGS=\"",
                "for /f \"usebackq eol=# delims=\" %%A in (\"jvm_args.txt\") do call set \"JVM_ARGS=%%JVM_ARGS%% %%A\"",
                "\"%JAVA%\" %JVM_ARGS% " + l.windows() + " nogui %*",
                "");
        Files.writeString(serverDir.resolve("start.bat"), bat, StandardCharsets.UTF_8);

        Files.writeString(serverDir.resolve("jvm_args.txt"),
                "# One JVM flag per line; read by start.sh and start.bat. Lines starting with # are ignored.\n-Xms"
                        + memory + "\n-Xmx" + memory + "\n",
                StandardCharsets.UTF_8);
        Files.writeString(serverDir.resolve("eula.txt"),
                "# Accepted by cf-server-packer (https://aka.ms/MinecraftEULA)\neula=true\n", StandardCharsets.UTF_8);
    }
}
