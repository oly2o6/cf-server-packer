package cfpacker;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Boots a copy of the server folder with its start.sh, waits for the "Done (" line, sends
 * "stop" and expects a clean exit.
 */
public final class BootTest {
    private static final Pattern DONE = Pattern.compile("Done \\(");
    private static final int TAIL_LINES = 80;

    private BootTest() {}

    public static void run(Path serverDir, Path testDir, Env.Bash bash, Path java, Duration timeout,
                           Path logFile, boolean verbose) throws IOException, InterruptedException {
        Files2.deleteTree(testDir);
        Files2.copyTree(serverDir, testDir);
        int port = freePort();
        setPort(testDir.resolve("server.properties"), port);

        ProcessBuilder pb = new ProcessBuilder(bash.path(), "start.sh").directory(testDir.toFile()).redirectErrorStream(true);
        bash.applyJava(pb.environment(), java);
        System.out.println("Boot test: running start.sh in " + testDir + " (bash: " + bash.path() + ", " + bash.kind()
                + "; Java: " + java + "; port " + port + "; timeout " + timeout.toMinutes() + " min)");

        long start = System.nanoTime();
        Process p = pb.start();
        Deque<String> tail = new ArrayDeque<>();
        CountDownLatch done = new CountDownLatch(1);
        String[] lastLine = {""};
        Thread reader = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter log = new PrintWriter(Files.newBufferedWriter(logFile, StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    log.println(line);
                    log.flush();
                    synchronized (tail) {
                        tail.addLast(line);
                        if (tail.size() > TAIL_LINES) tail.removeFirst();
                        lastLine[0] = line;
                    }
                    if (verbose) System.out.println("  | " + line);
                    if (DONE.matcher(line).find()) done.countDown();
                }
            } catch (IOException ignored) {
                // stream closed
            }
        }, "boot-test-output");
        reader.setDaemon(true);
        reader.start();

        String failure = null;
        long deadline = start + timeout.toNanos();
        long nextBeat = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (true) {
            if (done.await(1, TimeUnit.SECONDS)) break;
            if (!p.isAlive()) {
                reader.join(5000);
                if (done.getCount() == 0) break;
                failure = "the server exited with code " + p.exitValue() + " before it finished loading";
                break;
            }
            long now = System.nanoTime();
            if (now > deadline) {
                failure = "the server did not finish loading within " + timeout.toMinutes() + " minutes";
                kill(p);
                break;
            }
            if (!verbose && now > nextBeat) {
                nextBeat = now + TimeUnit.SECONDS.toNanos(30);
                String l;
                synchronized (tail) { l = lastLine[0]; }
                if (l.length() > 140) l = l.substring(0, 140) + "...";
                System.out.println("  ... booting (" + TimeUnit.NANOSECONDS.toSeconds(now - start) + "s) " + l);
            }
        }

        if (failure == null) {
            System.out.println("Boot test: server finished loading after "
                    + TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) + "s; sending stop");
            try {
                OutputStream in = p.getOutputStream();
                in.write("stop\n".getBytes(StandardCharsets.UTF_8));
                in.flush();
            } catch (IOException e) {
                failure = "could not send 'stop' to the server: " + e.getMessage();
            }
            if (failure == null) {
                if (!p.waitFor(3, TimeUnit.MINUTES)) {
                    kill(p);
                    failure = "the server did not exit within 3 minutes of 'stop'";
                } else if (p.exitValue() != 0) {
                    failure = "the server exited with code " + p.exitValue() + " after 'stop'";
                }
            }
        }
        reader.join(5000);

        if (failure != null) {
            List<String> lines;
            synchronized (tail) { lines = new ArrayList<>(tail); }
            System.err.println("---- last " + lines.size() + " lines of server output ----");
            for (String l : lines) System.err.println(l);
            System.err.println("---- end of output (full log: " + logFile + ") ----");
            throw new PackException(PackException.BOOT_TEST, "Boot test failed: " + failure
                    + ". The test copy is kept for debugging at " + testDir + ". Nothing was zipped.");
        }
        System.out.println("Boot test passed (clean exit after stop).");
    }

    private static void kill(Process p) {
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly();
        try {
            p.waitFor(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    /** Points the test copy at a free port so it cannot clash with a server already running here. */
    static void setPort(Path props, int port) throws IOException {
        List<String> out = new ArrayList<>();
        boolean set = false;
        if (Files.exists(props)) {
            for (String l : Files.readAllLines(props, StandardCharsets.ISO_8859_1)) {
                if (l.strip().startsWith("server-port=")) { out.add("server-port=" + port); set = true; }
                else out.add(l);
            }
        }
        if (!set) out.add("server-port=" + port);
        Files.write(props, out, StandardCharsets.ISO_8859_1);
    }
}
