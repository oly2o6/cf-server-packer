package cfpacker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * The clientonly list: one entry per line, '#' starts a comment, case-insensitive, matched
 * against jar file names. Three kinds of line:
 * <ul>
 *   <li>with '*' or '?': a wildcard pattern for the whole file name;</li>
 *   <li>ending in ".jar": an exact file name;</li>
 *   <li>anything else: a mod name. It matches a file name that starts with the name, where
 *       separators ('-', '_', '+', '.', space) are ignored on both sides, and the name is
 *       followed by a separator, a digit or the end. So "auto-third-person" matches
 *       "autothirdperson-1.2.0.jar", "sodium" matches "Sodium_1.0.jar" and "sodium1.20.jar",
 *       but not "sodiumextra-1.0.jar". A name ending in a separator ("cwb-") matches
 *       anything that starts with it.</li>
 * </ul>
 */
public final class ClientOnly {
    /** Characters treated as word separators in mod names and jar names. */
    static final String SEPARATORS = "-_+. ";

    private final List<String> lines = new ArrayList<>();
    private final List<Predicate<String>> matchers = new ArrayList<>();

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
            c.matchers.add(matcher(line));
        }
        return c;
    }

    static Predicate<String> matcher(String line) {
        if (line.indexOf('*') >= 0 || line.indexOf('?') >= 0 || line.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            Pattern p = Pattern.compile(globToRegex(line), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            return f -> p.matcher(f).matches();
        }
        return f -> nameMatches(line, f);
    }

    static boolean isSep(char c) {
        return SEPARATORS.indexOf(c) >= 0;
    }

    /** The mod-name rule (see the class comment). */
    static boolean nameMatches(String name, String fileName) {
        String f = fileName.toLowerCase(Locale.ROOT);
        int j = 0;
        boolean any = false;
        for (char c : name.toLowerCase(Locale.ROOT).toCharArray()) {
            if (isSep(c)) continue;
            while (any && j < f.length() && isSep(f.charAt(j))) j++;
            if (j >= f.length() || f.charAt(j) != c) return false;
            j++;
            any = true;
        }
        if (!any) return false;
        if (isSep(name.charAt(name.length() - 1))) return true;
        if (j == f.length()) return true;
        char next = f.charAt(j);
        return isSep(next) || Character.isDigit(next);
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

    /** The line that matches {@code fileName}, or null. */
    public String match(String fileName) {
        for (int i = 0; i < matchers.size(); i++) {
            if (matchers.get(i).test(fileName)) return lines.get(i);
        }
        return null;
    }

    public int size() {
        return matchers.size();
    }
}
