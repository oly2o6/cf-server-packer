package cfpacker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Mod loader detection, loader server files, and the generated start.sh. */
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

    /** Modern Forge/NeoForge launch through libraries/.../unix_args.txt (MC 1.17+). */
    private boolean usesArgsFile() {
        return (type == Type.FORGE && compareMc(mcVersion, "1.17") >= 0) || type == Type.NEOFORGE;
    }

    private String neoArtifact() {
        return mcVersion.equals("1.20.1") ? "forge" : "neoforge";
    }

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

    private String installerName() {
        return switch (type) {
            case FORGE -> "forge-installer.jar";
            case NEOFORGE -> "neoforge-installer.jar";
            case QUILT -> "quilt-installer.jar";
            case FABRIC -> "fabric-server-launch.jar";
        };
    }

    /** Downloads the installer (or Fabric's server launcher) into the server folder. */
    public void downloadServerFiles(Http http, Path serverDir) throws IOException {
        Path dest = serverDir.resolve(installerName());
        // a server pack may ship its own installer (ATM10: neoforge-21.1.268-installer.jar);
        // ours replaces it so the zip has exactly one
        try (var s = Files.list(serverDir)) {
            for (Path p : s.filter(Files::isRegularFile).toList()) {
                String n = p.getFileName().toString();
                if (isLoaderInstaller(n)) {
                    Files.delete(p);
                    System.out.println("Removed the server pack's own loader file " + n + " (replaced by " + installerName() + ")");
                }
            }
        }
        switch (type) {
            case FORGE -> {
                String base = "https://maven.minecraftforge.net/net/minecraftforge/forge/";
                // old (1.7-1.9) artifacts carry the MC version again as a suffix
                List<String> candidates = List.of(mcVersion + "-" + version, mcVersion + "-" + version + "-" + mcVersion);
                IOException last = null;
                for (String v : candidates) {
                    try {
                        http.download(base + v + "/forge-" + v + "-installer.jar", dest, null);
                        return;
                    } catch (Http.StatusException e) {
                        last = e;
                    }
                }
                throw last;
            }
            case NEOFORGE -> {
                String a = neoArtifact();
                String v = a.equals("forge") ? mcVersion + "-" + version : version;
                http.download("https://maven.neoforged.net/releases/net/neoforged/" + a + "/" + v + "/" + a + "-" + v
                        + "-installer.jar", dest, null);
            }
            case FABRIC -> {
                String installer = null;
                for (Object o : Json.arr(Json.parse(http.getText("https://meta.fabricmc.net/v2/versions/installer")))) {
                    Map<String, Object> m = Json.obj(o);
                    if (Json.bool(m, "stable", false)) { installer = Json.str(m, "version"); break; }
                }
                if (installer == null) throw new IOException("No stable Fabric installer version found");
                http.download("https://meta.fabricmc.net/v2/versions/loader/" + mcVersion + "/" + version + "/"
                        + installer + "/server/jar", dest, null);
            }
            case QUILT -> {
                String base = "https://maven.quiltmc.org/repository/release/org/quiltmc/quilt-installer/";
                String meta = http.getText(base + "maven-metadata.xml");
                Matcher m = Pattern.compile("<release>([^<]+)</release>").matcher(meta);
                if (!m.find()) throw new IOException("Cannot read the latest Quilt installer version");
                String v = m.group(1).strip();
                http.download(base + v + "/quilt-installer-" + v + ".jar", dest, null);
            }
        }
    }

    /** Writes start.sh (LF endings), jvm_args.txt and eula.txt. */
    public void writeScripts(Path serverDir, String memory, String packLabel) throws IOException {
        int java = requiredJava(mcVersion);
        StringBuilder s = new StringBuilder();
        s.append("#!/usr/bin/env bash\n");
        s.append("# Generated by cf-server-packer for ").append(packLabel).append('\n');
        s.append("# Minecraft ").append(mcVersion).append(", ").append(displayName()).append(". Needs Java ").append(java).append(".\n");
        s.append("# JVM flags (memory etc.) come from jvm_args.txt. To use a specific Java:\n");
        s.append("#   JAVA=/path/to/java").append(java).append("/bin/java bash start.sh\n");
        s.append("cd \"$(dirname \"$0\")\" || exit 1\n");
        s.append("JAVA=\"${JAVA:-java}\"\n");
        s.append("JVM_ARGS=\"$(grep -v '^[[:space:]]*#' jvm_args.txt 2>/dev/null | tr -d '\\r' | tr '\\n' ' ')\"\n\n");

        if (type != Type.FABRIC) {
            s.append("if [ ! -f .loader-installed ]; then\n");
            s.append("  echo \"[start.sh] First run: installing ").append(displayName()).append(" for Minecraft ").append(mcVersion).append("...\"\n");
            String install = switch (type) {
                case FORGE, NEOFORGE -> "\"$JAVA\" -jar " + installerName() + " --installServer";
                case QUILT -> "\"$JAVA\" -jar quilt-installer.jar install server " + mcVersion + " " + version
                        + " --download-server --install-dir=.";
                default -> throw new IllegalStateException();
            };
            s.append("  ").append(install).append(" || { echo \"[start.sh] Loader install failed\" >&2; exit 1; }\n");
            s.append("  touch .loader-installed\n");
            s.append("fi\n\n");
        }

        if (usesArgsFile()) {
            String unix = argsFile();
            String win = unix.substring(0, unix.length() - "unix_args.txt".length()) + "win_args.txt";
            s.append("ARGS_FILE=").append(unix).append('\n');
            s.append("# a Windows java.exe (run from Git Bash or WSL) needs the ;-separated classpath\n");
            s.append("case \"$JAVA\" in *.exe|*.EXE) ARGS_FILE=").append(win).append(" ;; esac\n");
            s.append("exec \"$JAVA\" $JVM_ARGS \"@$ARGS_FILE\" nogui \"$@\"\n");
        } else if (type == Type.FORGE) {
            s.append("SERVER_JAR=\"$(ls forge-*.jar 2>/dev/null | grep -v installer | head -n 1)\"\n");
            s.append("if [ -z \"$SERVER_JAR\" ]; then echo \"[start.sh] No Forge server jar found\" >&2; exit 1; fi\n");
            s.append("exec \"$JAVA\" $JVM_ARGS -jar \"$SERVER_JAR\" nogui \"$@\"\n");
        } else if (type == Type.QUILT) {
            s.append("exec \"$JAVA\" $JVM_ARGS -jar quilt-server-launch.jar nogui \"$@\"\n");
        } else {
            s.append("exec \"$JAVA\" $JVM_ARGS -jar fabric-server-launch.jar nogui \"$@\"\n");
        }

        Files.writeString(serverDir.resolve("start.sh"), s.toString(), StandardCharsets.UTF_8);
        Files.writeString(serverDir.resolve("jvm_args.txt"),
                "# One JVM flag per line; read by start.sh. Lines starting with # are ignored.\n-Xms" + memory + "\n-Xmx" + memory + "\n",
                StandardCharsets.UTF_8);
        Files.writeString(serverDir.resolve("eula.txt"),
                "# Accepted by cf-server-packer (https://aka.ms/MinecraftEULA)\neula=true\n", StandardCharsets.UTF_8);
    }
}
