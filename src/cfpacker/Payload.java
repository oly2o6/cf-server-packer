package cfpacker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes {@code <ModpackName>_payload/}: the resource-library fields for the pack (payload.txt
 * to read and copy from, payload.json for tools) and its icon image.
 */
final class Payload {
    private Payload() {}

    /** Fields, in the order of the resource library form. */
    record Fields(String slug, String title, String subtitle, String description, String developer,
                  String releaseDate, String theme, List<String> tags, String setupNotes, String iconFile) {}

    static Path write(Http http, CurseForge cf, Map<String, Object> mod, Map<String, Object> file, Path outputDir,
                      String folderName) throws IOException {
        Path dir = outputDir.resolve(folderName);
        Files2.deleteTree(dir);
        Files.createDirectories(dir);

        String icon = writeIcon(http, Json.obj(mod.get("logo")), dir);

        String fullDescription;
        try {
            fullDescription = htmlToText(cf.getDescription(Json.num(mod, "id", 0)));
        } catch (PackException e) {
            System.out.println("Warning: could not read the pack description: " + e.getMessage());
            fullDescription = "";
        }
        String description = shortDescription(fullDescription);
        if (!fullDescription.isEmpty()) {
            Files.writeString(dir.resolve("description_full.txt"),
                    fullDescription.replace("\n", System.lineSeparator()) + System.lineSeparator(), StandardCharsets.UTF_8);
        }

        List<String> authors = new ArrayList<>();
        for (Object a : Json.arr(mod.get("authors"))) authors.add(Json.str(Json.obj(a), "name"));
        List<String> tags = new ArrayList<>();
        for (Object c : Json.arr(mod.get("categories"))) {
            String n = Json.str(Json.obj(c), "name");
            if (n != null && !tags.contains(n)) tags.add(n);
        }
        String name = Json.str(mod, "name");
        name = nz(name).replaceAll("\\s+", " ").strip();
        Fields f = new Fields(Json.str(mod, "slug"), name, nz(Json.str(mod, "summary")).replaceAll("\\s+", " ").strip(), description,
                String.join(", ", authors), releaseDate(Json.str(mod, "dateCreated")), theme(name, authors), tags, "", icon);

        Files.writeString(dir.resolve("payload.txt"), toText(f), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("payload.json"), toJson(f), StandardCharsets.UTF_8);
        return dir;
    }

    static final int ICON_SIZE = 400;

    /**
     * Downloads the CurseForge logo and writes it as a 400x400 lossless WebP (icon.webp),
     * centre-cropped to a square. If no version of the logo can be decoded, the original
     * download is kept as icon.&lt;ext&gt;. Returns the file name, or "" if there is no logo.
     */
    static String writeIcon(Http http, Map<String, Object> logo, Path dir) {
        List<String> urls = new ArrayList<>();
        for (String k : new String[] {"url", "thumbnailUrl"}) {
            String u = Json.str(logo, k);
            if (u != null && !u.isBlank() && !urls.contains(u)) urls.add(u);
        }
        if (urls.isEmpty()) return "";
        Path raw = null;
        String rawExt = "png";
        for (String u : urls) {
            String ext = u.replaceAll("[?#].*$", "");
            ext = ext.contains(".") ? ext.substring(ext.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "png";
            if (!ext.matches("png|jpg|jpeg|webp|gif|bmp")) ext = "png";
            Path tmp = dir.resolve("icon-download." + ext);
            try {
                http.download(Http.encodeFileName(u), tmp, null);
                java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(tmp.toFile());
                if (img != null) {
                    Files.write(dir.resolve("icon.webp"), WebP.encodeLossless(WebP.squareResize(img, ICON_SIZE)));
                    Files.deleteIfExists(tmp);
                    if (raw != null) Files.deleteIfExists(raw);
                    return "icon.webp";
                }
                if (raw == null) { raw = tmp; rawExt = ext; } else Files.deleteIfExists(tmp);
            } catch (IOException | RuntimeException e) {
                System.out.println("Warning: could not process the pack icon " + u + ": " + e.getMessage());
            }
        }
        if (raw != null) {
            try {
                Path kept = dir.resolve("icon." + rawExt);
                Files.move(raw, kept, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                System.out.println("Warning: the pack icon's format could not be read, so it was not converted to a "
                        + ICON_SIZE + "x" + ICON_SIZE + " WebP; the original is " + kept.getFileName());
                return kept.getFileName().toString();
            } catch (IOException e) {
                return "";
            }
        }
        return "";
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /**
     * The opening of the description, as one line: leading headings (short lines without
     * sentence punctuation) are skipped, then prose paragraphs are joined until about 300
     * characters, stopping at the first list item or heading.
     */
    static String shortDescription(String full) {
        StringBuilder b = new StringBuilder();
        for (String p : full.split("\n\n")) {
            p = p.strip().replaceAll("\\s*\n\\s*", " ");
            if (p.isEmpty()) continue;
            boolean heading = p.length() < 90 && !p.matches(".*[.!?:)]$");
            boolean listItem = p.startsWith("- ");
            if (b.length() == 0) {
                if (heading || listItem) continue;
            } else if (heading || listItem || b.length() >= 300) {
                break;
            }
            if (b.length() > 0) b.append(' ');
            b.append(p);
            if (b.length() >= 300) break;
        }
        return b.length() > 0 ? b.toString() : full.replaceAll("\\s+", " ").strip();
    }

    /** MM/DD/YYYY (UTC) of the project's creation on CurseForge. */
    static String releaseDate(String iso) {
        try {
            return DateTimeFormatter.ofPattern("MM/dd/yyyy").format(Instant.parse(iso).atZone(ZoneOffset.UTC));
        } catch (RuntimeException e) {
            return "";
        }
    }

    /**
     * yellow for All the Mods packs; blue for LunaPixel, Technic/Tekkit and FTB packs; green
     * for everything else. Decided from the pack name and its CurseForge authors.
     */
    static String theme(String name, List<String> authors) {
        String n = nz(name).toLowerCase(Locale.ROOT);
        StringBuilder a = new StringBuilder();
        for (String s : authors) a.append(' ').append(nz(s).toLowerCase(Locale.ROOT));
        String au = a.toString();
        if (n.contains("all the mods") || n.matches("^atm\\s*\\d.*") || n.matches(".*\\batm\\s*\\d+.*")
                || au.contains("atmteam") || au.contains("allthemods")) {
            return "yellow";
        }
        if (n.contains("lunapixel") || au.contains("lunapixel")
                || n.contains("technic") || n.contains("tekkit") || au.contains("technic") || au.contains("tekkit")
                || n.matches("(^|.*\\W)ftb(\\W.*|$)") || au.matches(".*\\bftb.*") || au.contains("feed the beast")) {
            return "blue";
        }
        return "green";
    }

    /** CurseForge description HTML to plain text paragraphs. */
    static String htmlToText(String html) {
        if (html == null) return "";
        String s = html.replace("\r", "");
        s = s.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", "");
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)<li[^>]*>", "\n- ");
        s = s.replaceAll("(?i)</(p|div|h[1-6]|li|ul|ol|tr|table|blockquote)>", "\n\n");
        s = s.replaceAll("(?s)<[^>]+>", "");
        s = unescape(s);
        s = s.replace(' ', ' ');
        StringBuilder out = new StringBuilder();
        for (String line : s.split("\n", -1)) out.append(line.strip().replaceAll("[ \\t]+", " ")).append('\n');
        return out.toString().replaceAll("\n{3,}", "\n\n").strip();
    }

    static String unescape(String s) {
        Matcher m = Pattern.compile("&(#x[0-9a-fA-F]+|#\\d+|[a-zA-Z]+);").matcher(s);
        StringBuilder b = new StringBuilder();
        while (m.find()) {
            String e = m.group(1), r;
            if (e.startsWith("#x") || e.startsWith("#X")) r = new String(Character.toChars(Integer.parseInt(e.substring(2), 16)));
            else if (e.startsWith("#")) r = new String(Character.toChars(Integer.parseInt(e.substring(1))));
            else r = switch (e) {
                case "amp" -> "&";
                case "lt" -> "<";
                case "gt" -> ">";
                case "quot" -> "\"";
                case "apos" -> "'";
                case "nbsp" -> " ";
                case "ndash" -> "–";
                case "mdash" -> "—";
                case "hellip" -> "…";
                case "rsquo", "lsquo" -> "'";
                case "rdquo", "ldquo" -> "\"";
                default -> m.group();
            };
            m.appendReplacement(b, Matcher.quoteReplacement(r));
        }
        m.appendTail(b);
        return b.toString();
    }

    static String toText(Fields f) {
        String nl = System.lineSeparator();
        StringBuilder b = new StringBuilder();
        b.append("Slug: ").append(nz(f.slug())).append(nl);
        b.append("Title: ").append(nz(f.title())).append(nl);
        b.append("Subtitle: ").append(nz(f.subtitle())).append(nl);
        b.append("Developer: ").append(nz(f.developer())).append(nl);
        b.append("Release Date: ").append(nz(f.releaseDate())).append(nl);
        b.append("Theme: ").append(nz(f.theme())).append(nl);
        b.append("Tags: ").append(String.join(", ", f.tags())).append(nl);
        b.append("Setup Notes: ").append(nz(f.setupNotes())).append(nl);
        b.append("Icon Image: ").append(f.iconFile().isEmpty() ? "(none on CurseForge)" : f.iconFile()).append(nl);
        b.append(nl).append("Description:").append(nl).append(nz(f.description()).replace("\n", nl)).append(nl);
        b.append(nl).append("(Full CurseForge description: description_full.txt)").append(nl);
        return b.toString();
    }

    static String toJson(Fields f) {
        StringJoiner tags = new StringJoiner(", ", "[", "]");
        for (String t : f.tags()) tags.add(Json.quote(t));
        return "{\n"
                + "  \"slug\": " + Json.quote(nz(f.slug())) + ",\n"
                + "  \"title\": " + Json.quote(nz(f.title())) + ",\n"
                + "  \"subtitle\": " + Json.quote(nz(f.subtitle())) + ",\n"
                + "  \"description\": " + Json.quote(nz(f.description())) + ",\n"
                + "  \"developer\": " + Json.quote(nz(f.developer())) + ",\n"
                + "  \"releaseDate\": " + Json.quote(nz(f.releaseDate())) + ",\n"
                + "  \"theme\": " + Json.quote(nz(f.theme())) + ",\n"
                + "  \"tags\": " + tags + ",\n"
                + "  \"setupNotes\": " + Json.quote(nz(f.setupNotes())) + ",\n"
                + "  \"iconImage\": " + Json.quote(nz(f.iconFile())) + "\n"
                + "}\n";
    }
}
