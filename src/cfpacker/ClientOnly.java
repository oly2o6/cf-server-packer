package cfpacker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The clientonly list: one pattern per line, '#' starts a comment, case-insensitive, matched
 * against whole jar file names. '*' matches any run of characters and '?' one character, so a
 * line without wildcards must equal the file name.
 */
public final class ClientOnly {
    private final List<String> lines = new ArrayList<>();
    private final List<Pattern> patterns = new ArrayList<>();

    public static ClientOnly load(Path file) {
        if (!Files.isRegularFile(file)) {
            throw new PackException(PackException.USAGE, "clientonly file not found: " + file.toAbsolutePath()
                    + " (create it, or pass --clientonly <path>; an empty file is allowed)");
        }
        try {
            return parse(Files.readAllLines(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new PackException(PackException.USAGE, "Cannot read clientonly file " + file + ": " + e.getMessage(), e);
        }
    }

    public static ClientOnly parse(List<String> raw) {
        ClientOnly c = new ClientOnly();
        for (String line : raw) {
            int hash = line.indexOf('#');
            if (hash >= 0) line = line.substring(0, hash);
            line = line.strip();
            if (line.isEmpty()) continue;
            c.lines.add(line);
            c.patterns.add(Pattern.compile(globToRegex(line), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
        }
        return c;
    }

    static String globToRegex(String glob) {
        StringBuilder b = new StringBuilder();
        StringBuilder lit = new StringBuilder();
        for (char c : glob.toCharArray()) {
            if (c == '*' || c == '?') {
                if (lit.length() > 0) { b.append(Pattern.quote(lit.toString())); lit.setLength(0); }
                b.append(c == '*' ? ".*" : ".");
            } else {
                lit.append(c);
            }
        }
        if (lit.length() > 0) b.append(Pattern.quote(lit.toString()));
        return b.toString();
    }

    /** The pattern line that matches {@code fileName}, or null. */
    public String match(String fileName) {
        for (int i = 0; i < patterns.size(); i++) {
            if (patterns.get(i).matcher(fileName).matches()) return lines.get(i);
        }
        return null;
    }

    public int size() {
        return patterns.size();
    }
}
