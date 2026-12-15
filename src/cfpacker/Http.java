package cfpacker;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;

/** HTTP helpers with retries. Never logs request headers (the API key travels in one). */
public final class Http {
    private static final String USER_AGENT = "cf-server-packer/1.0";
    static final int RETRIES = 4;

    private final HttpClient client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .connectTimeout(Duration.ofSeconds(20))
            .build();

    /** Thrown for a definitive HTTP status that retrying will not fix (4xx). */
    public static final class StatusException extends IOException {
        private static final long serialVersionUID = 1L;
        public final int status;

        StatusException(int status, String msg) {
            super(msg);
            this.status = status;
        }
    }

    public String getText(String url, String... headers) throws IOException {
        return sendText(HttpRequest.newBuilder(URI.create(url)).GET(), url, headers);
    }

    /** One quick GET (no retries), for optional resources. Returns the body or throws. */
    public String getTextOnce(String url, Duration timeout, String... headers) throws IOException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).GET().timeout(timeout).header("User-Agent", USER_AGENT);
        for (int h = 0; h + 1 < headers.length; h += 2) b.header(headers[h], headers[h + 1]);
        try {
            HttpResponse<String> r = client.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (r.statusCode() < 200 || r.statusCode() >= 300) throw new StatusException(r.statusCode(), "HTTP " + r.statusCode());
            return r.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }

    public String postJson(String url, String body, String... headers) throws IOException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        return sendText(b, url, headers);
    }

    private String sendText(HttpRequest.Builder b, String url, String... headers) throws IOException {
        b.header("User-Agent", USER_AGENT).header("Accept", "application/json").timeout(Duration.ofSeconds(60));
        for (int h = 0; h + 1 < headers.length; h += 2) b.header(headers[h], headers[h + 1]);
        HttpRequest req = b.build();
        IOException last = null;
        for (int attempt = 1; attempt <= RETRIES; attempt++) {
            try {
                HttpResponse<String> r = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int st = r.statusCode();
                if (st >= 200 && st < 300) return r.body();
                String msg = "HTTP " + st + " from " + url;
                if (st >= 400 && st < 500 && st != 429) throw new StatusException(st, msg);
                last = new IOException(msg);
            } catch (StatusException e) {
                throw e;
            } catch (IOException e) {
                last = e;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
            backoff(attempt);
        }
        throw last;
    }

    /**
     * Downloads {@code url} to {@code dest}, retrying on failure. If {@code sha1} is non-null the
     * download is verified and retried on mismatch.
     */
    public void download(String url, Path dest, String sha1) throws IOException {
        IOException last = null;
        for (int attempt = 1; attempt <= RETRIES; attempt++) {
            Path tmp = dest.resolveSibling(dest.getFileName() + ".part");
            try {
                Files.createDirectories(dest.getParent());
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .header("User-Agent", USER_AGENT)
                        .timeout(Duration.ofMinutes(10))
                        .GET().build();
                HttpResponse<InputStream> r = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
                int st = r.statusCode();
                if (st < 200 || st >= 300) {
                    r.body().close();
                    String msg = "HTTP " + st + " downloading " + url;
                    if (st >= 400 && st < 500 && st != 429) throw new StatusException(st, msg);
                    throw new IOException(msg);
                }
                MessageDigest md = MessageDigest.getInstance("SHA-1");
                try (InputStream in = r.body(); OutputStream out = Files.newOutputStream(tmp)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        md.update(buf, 0, n);
                        out.write(buf, 0, n);
                    }
                }
                if (sha1 != null) {
                    String got = HexFormat.of().formatHex(md.digest());
                    if (!got.equalsIgnoreCase(sha1)) {
                        throw new IOException("SHA-1 mismatch for " + url + " (expected " + sha1 + ", got " + got + ")");
                    }
                }
                Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (StatusException e) {
                Files.deleteIfExists(tmp);
                throw e;
            } catch (IOException e) {
                Files.deleteIfExists(tmp);
                last = e;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
            backoff(attempt);
        }
        throw last;
    }

    private static void backoff(int attempt) {
        if (attempt >= RETRIES) return;
        try {
            Thread.sleep(1000L * attempt * attempt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Percent-encodes the last path segment (the file name) of a download URL. */
    public static String encodeFileName(String url) {
        int slash = url.lastIndexOf('/');
        if (slash < 0) return url;
        String name = url.substring(slash + 1);
        if (name.matches(".*%[0-9A-Fa-f]{2}.*")) return url; // already encoded
        StringBuilder b = new StringBuilder(url.substring(0, slash + 1));
        for (byte by : name.getBytes(StandardCharsets.UTF_8)) {
            int c = by & 0xff;
            boolean unreserved = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '.' || c == '_' || c == '~';
            if (unreserved) b.append((char) c);
            else b.append('%').append(String.format("%02X", c));
        }
        return b.toString();
    }
}
