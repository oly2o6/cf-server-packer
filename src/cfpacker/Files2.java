package cfpacker;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** File-system helpers: zip extraction, recursive copy and delete. */
public final class Files2 {
    private Files2() {}

    /** The only characters allowed in a file or folder name of the server. */
    static final java.util.regex.Pattern SAFE_NAME = java.util.regex.Pattern.compile("[A-Za-z0-9._\\-+'&()\\[\\]!$, ]+");

    /** The allowed characters, for messages. */
    public static final String ALLOWED = "A-Z a-z 0-9 - _ . + ' & ( ) [ ] ! $ , and space";

    /**
     * Server-relative paths (forward slashes) of every file or folder whose own name has a
     * character outside {@link #ALLOWED}. The contents of a rejected folder
     * are not listed separately. Sorted.
     */
    public static List<String> badNames(Path root) throws IOException {
        List<String> bad = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) {
                if (d.equals(root) || isSafe(d)) return FileVisitResult.CONTINUE;
                bad.add(rel(d) + "/");
                return FileVisitResult.SKIP_SUBTREE;
            }

            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
                if (!isSafe(f)) bad.add(rel(f));
                return FileVisitResult.CONTINUE;
            }

            private boolean isSafe(Path p) {
                return SAFE_NAME.matcher(p.getFileName().toString()).matches();
            }

            private String rel(Path p) {
                return root.relativize(p).toString().replace('\\', '/');
            }
        });
        bad.sort(String.CASE_INSENSITIVE_ORDER);
        return bad;
    }

    /** The disallowed characters of the last name in {@code path}, e.g. "space, '+'". */
    public static String badChars(String path) {
        String name = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        name = name.substring(name.lastIndexOf('/') + 1);
        Set<String> out = new LinkedHashSet<>();
        name.codePoints().forEach(c -> {
            if (!SAFE_NAME.matcher(new String(Character.toChars(c))).matches()) {
                out.add(c == ' ' ? "space" : c < 0x20 || c == 0x7f ? String.format("control U+%04X", c)
                        : c > 0x7e ? String.format("\"%s\" (U+%04X)", new String(Character.toChars(c)), c)
                        : "\"" + (char) c + "\"");
            }
        });
        return String.join(", ", out);
    }

    /** Reads one entry of a zip as UTF-8 text, or null if absent. */
    public static String readEntry(Path zip, String name) throws IOException {
        try (ZipFile z = new ZipFile(zip.toFile())) {
            ZipEntry e = z.getEntry(name);
            if (e == null) return null;
            try (InputStream in = z.getInputStream(e)) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
    }

    /**
     * Extracts entries under {@code prefix} (e.g. "overrides/"; "" for all) into {@code dest},
     * with the prefix removed. Entries that would escape {@code dest} are rejected.
     */
    public static int extract(Path zip, String prefix, Path dest) throws IOException {
        int count = 0;
        Path root = dest.toAbsolutePath().normalize();
        try (ZipFile z = new ZipFile(zip.toFile())) {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName().replace('\\', '/');
                if (!name.startsWith(prefix)) continue;
                String rel = name.substring(prefix.length());
                if (rel.isEmpty()) continue;
                Path target = root.resolve(rel).normalize();
                if (!target.startsWith(root)) throw new IOException("Unsafe path in zip: " + name);
                if (e.isDirectory() || name.endsWith("/")) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    try (InputStream in = z.getInputStream(e)) {
                        Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * If every entry of the zip sits under one top-level folder, returns "folder/"; else "".
     * Server packs are often wrapped like that.
     */
    public static String commonTopFolder(Path zip) throws IOException {
        Set<String> tops = new LinkedHashSet<>();
        boolean rootFile = false;
        try (ZipFile z = new ZipFile(zip.toFile())) {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName().replace('\\', '/');
                int slash = n.indexOf('/');
                if (slash < 0) rootFile = true;
                else tops.add(n.substring(0, slash));
            }
        }
        return !rootFile && tops.size() == 1 ? tops.iterator().next() + "/" : "";
    }

    public static void copyTree(Path src, Path dest) throws IOException {
        Files.walkFileTree(src, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(dest.resolve(src.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, dest.resolve(src.relativize(file).toString()), StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    public static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p)) return;
        Files.walkFileTree(p, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                file.toFile().setWritable(true);
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** Regular files directly inside {@code dir} (empty if it does not exist). */
    public static List<Path> listFiles(Path dir) throws IOException {
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (Stream<Path> s = Files.list(dir)) {
            s.filter(Files::isRegularFile).sorted().forEach(out::add);
        }
        return out;
    }
}
