package cfpacker;

import java.io.File;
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

/** Finds bash and a Java of the right version for the boot test. */
public final class Env {
    private Env() {}

    public enum BashKind { NATIVE, GIT_BASH, WSL }

    public record Bash(String path, BashKind kind) {
        /** Sets JAVA for start.sh in a way this kind of bash will understand. */
        public void applyJava(Map<String, String> env, Path java) {
            String p = java.toAbsolutePath().toString();
            switch (kind) {
                case NATIVE -> env.put("JAVA", p);
                case GIT_BASH -> env.put("JAVA", p.replace('\\', '/'));
                case WSL -> {
                    env.put("JAVA", p);
                    // forward JAVA into WSL, translating the Windows path (/p)
                    String w = env.getOrDefault("WSLENV", "");
                    env.put("WSLENV", w.isEmpty() ? "JAVA/p" : w + ":JAVA/p");
                }
            }
        }
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().startsWith("windows");
    }

    public static Bash findBash(String override) {
        List<String> candidates = new ArrayList<>();
        if (override != null) {
            candidates.add(override);
        } else if (isWindows()) {
            for (String base : new String[] {System.getenv("ProgramFiles"), System.getenv("ProgramFiles(x86)"),
                    System.getenv("LOCALAPPDATA") == null ? null : System.getenv("LOCALAPPDATA") + "\\Programs"}) {
                if (base != null) candidates.add(base + "\\Git\\bin\\bash.exe");
            }
            Path onPath = onPath("bash.exe");
            if (onPath != null) candidates.add(onPath.toString());
        } else {
            Path onPath = onPath("bash");
            if (onPath != null) candidates.add(onPath.toString());
            candidates.add("/bin/bash");
        }
        List<String> problems = new ArrayList<>();
        for (String c : candidates) {
            if (!Files.isRegularFile(Path.of(c))) continue;
            String uname = probe(c);
            if (uname == null) {
                problems.add(c + " did not run");
                continue;
            }
            String u = uname.toLowerCase();
            BashKind kind = !isWindows() ? BashKind.NATIVE
                    : (u.contains("microsoft") || u.contains("wsl")) ? BashKind.WSL
                    : BashKind.GIT_BASH;
            return new Bash(c, kind);
        }
        String why = problems.isEmpty() ? "" : " (" + String.join("; ", problems) + ")";
        String how = isWindows()
                ? "Install Git for Windows (https://git-scm.com/download/win), which includes Git Bash, or WSL with a "
                  + "Linux distribution (run 'wsl --install'), or pass --bash <path to bash.exe>."
                : "Install bash with your package manager, or pass --bash <path>.";
        throw new PackException(PackException.ENVIRONMENT,
                "The boot test runs start.sh and needs bash, but no working bash was found" + why + ". " + how
                        + " Nothing was zipped.");
    }

    private static String probe(String bash) {
        try {
            Process p = new ProcessBuilder(bash, "-c", "uname -sr").redirectErrorStream(true).start();
            p.getOutputStream().close();
            byte[] out = p.getInputStream().readAllBytes();
            if (!p.waitFor(60, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            String s = new String(out, StandardCharsets.UTF_8).replace("\0", "").strip();
            return p.exitValue() == 0 && !s.isEmpty() ? s : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    static Path onPath(String exe) {
        String path = System.getenv("PATH");
        if (path == null) return null;
        for (String dir : path.split(File.pathSeparator)) {
            if (dir.isBlank()) continue;
            try {
                Path p = Path.of(dir.strip().replace("\"", ""), exe);
                if (Files.isRegularFile(p)) return p;
            } catch (RuntimeException ignored) {
                // malformed PATH entry
            }
        }
        return null;
    }

    /** --java (a java binary or a JDK/JRE folder), else JAVA_HOME, else java on PATH. */
    public static Path resolveJava(String override) {
        String exe = isWindows() ? "java.exe" : "java";
        if (override != null) {
            Path p = Path.of(override);
            if (Files.isDirectory(p)) p = p.resolve("bin").resolve(exe);
            if (!Files.isRegularFile(p)) {
                throw new PackException(PackException.ENVIRONMENT, "--java: no Java executable at " + p);
            }
            return p.toAbsolutePath();
        }
        String home = System.getenv("JAVA_HOME");
        if (home != null && !home.isBlank()) {
            Path p = Path.of(home, "bin", exe);
            if (Files.isRegularFile(p)) return p;
        }
        Path p = onPath(exe);
        if (p == null) {
            throw new PackException(PackException.ENVIRONMENT, "No Java found (JAVA_HOME / PATH). Pass --java <path>.");
        }
        return p;
    }

    /** Major version reported by {@code java -version}, or -1. */
    public static int javaMajor(Path java) {
        try {
            Process p = new ProcessBuilder(java.toString(), "-version").redirectErrorStream(true).start();
            p.getOutputStream().close();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            p.waitFor(60, TimeUnit.SECONDS);
            Matcher m = Pattern.compile("version \"(\\d+)(?:\\.(\\d+))?").matcher(out);
            if (!m.find()) return -1;
            int first = Integer.parseInt(m.group(1));
            return first == 1 && m.group(2) != null ? Integer.parseInt(m.group(2)) : first;
        } catch (IOException e) {
            return -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        }
    }

    /**
     * With --java: checks it is exactly the major version the pack needs. Without: looks at
     * JAVA_HOME, PATH and the usual install folders and takes the first of the right version.
     */
    public static Path checkJava(String override, int required, String mcVersion) {
        if (override != null) {
            Path java = resolveJava(override);
            int major = javaMajor(java);
            if (major != required) {
                throw new PackException(PackException.ENVIRONMENT, "Minecraft " + mcVersion + " needs Java " + required
                        + ", but " + java + " is " + (major < 0 ? "not a working Java" : "Java " + major)
                        + ". Pass --java <path to a Java " + required + " java executable or install folder>. Nothing was zipped.");
            }
            return java;
        }
        List<String> found = new ArrayList<>();
        for (Path java : installedJavas()) {
            int major = javaMajor(java);
            if (major == required) return java;
            if (major > 0) found.add("Java " + major + " (" + java + ")");
        }
        throw new PackException(PackException.ENVIRONMENT, "Minecraft " + mcVersion + " needs Java " + required
                + ", which is not installed here. Found: " + (found.isEmpty() ? "none" : String.join(", ", found))
                + ". Install Java " + required + " (e.g. Eclipse Temurin " + required + " from https://adoptium.net) or pass "
                + "--java <path>. Nothing was zipped.");
    }

    /** Java executables from JAVA_HOME, PATH and common install folders, without duplicates. */
    static List<Path> installedJavas() {
        String exe = isWindows() ? "java.exe" : "java";
        java.util.LinkedHashSet<Path> out = new java.util.LinkedHashSet<>();
        String home = System.getenv("JAVA_HOME");
        if (home != null && !home.isBlank()) out.add(Path.of(home, "bin", exe));
        Path onPath = onPath(exe);
        if (onPath != null) out.add(onPath);
        List<Path> roots = new ArrayList<>();
        if (isWindows()) {
            for (String pf : new String[] {System.getenv("ProgramFiles"), System.getenv("ProgramFiles(x86)")}) {
                if (pf == null) continue;
                for (String vendor : new String[] {"Java", "Eclipse Adoptium", "Eclipse Foundation", "Microsoft", "Zulu",
                        "Amazon Corretto", "BellSoft", "Semeru", "AdoptOpenJDK", "OpenJDK"}) {
                    roots.add(Path.of(pf, vendor));
                }
            }
        } else {
            roots.add(Path.of("/usr/lib/jvm"));
            roots.add(Path.of("/Library/Java/JavaVirtualMachines"));
        }
        String user = System.getProperty("user.home");
        if (user != null) roots.add(Path.of(user, ".jdks"));
        for (Path root : roots) {
            if (!Files.isDirectory(root)) continue;
            try (var s = Files.list(root)) {
                s.sorted().forEach(d -> {
                    for (Path c : List.of(d.resolve("bin").resolve(exe), d.resolve("Contents/Home/bin").resolve(exe))) {
                        if (Files.isRegularFile(c)) out.add(c);
                    }
                });
            } catch (IOException ignored) {
                // unreadable folder
            }
        }
        List<Path> result = new ArrayList<>();
        for (Path p : out) if (Files.isRegularFile(p)) result.add(p.toAbsolutePath().normalize());
        return result.stream().distinct().toList();
    }
}
