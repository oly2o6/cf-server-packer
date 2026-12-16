package cfpacker;

import java.nio.file.Path;
import java.time.Duration;

/** Command-line entry point. */
public final class Main {
    static final String USAGE = """
            Usage: java -jar cf-server-packer.jar <modpack> [options]

              <modpack>  CurseForge modpack link, e.g.
                         https://www.curseforge.com/minecraft/modpacks/<slug>
                         https://www.curseforge.com/minecraft/modpacks/<slug>/files/<fileId>
                         or a numeric project id

            Options:
              --api-key <key>        CurseForge API key (default: env CURSEFORGE_API_KEY)
              --clientonly-url <url> shared client-only list, fetched first (default: the
                                     cf-server-packer GitHub repo's clientonly.txt; "none" = skip)
              --clientonly <path>    local client-only list, used if the shared one can't be
                                     fetched (default: ./clientonly.txt, else the one beside the jar)
              --output <dir>         where the zip goes (default: ./output)
              --work-dir <dir>       scratch folder (default: ./work)
              --keep-work            keep the work folder after a successful run
              --resume               continue a run that stopped after the server folder was
                                     built (missing files, bad names, failed boot test), after
                                     fixing it by hand in work/<pack>/server; nothing is
                                     downloaded again. Without a stopped run: a normal run
              --blocked-dir <dir>    files downloaded by hand for API-blocked mods (default: ./blocked-mods)
              --downloads-dir <dir>  also look here for hand-downloaded files (default: ~/Downloads)
              --no-cdn               don't fetch API-blocked files from the CurseForge CDN
              --allow-missing        zip even if some required files still could not be downloaded
              --memory <size>        heap for jvm_args.txt, e.g. 6G or 6144M (default: 4G)
              --java <path>          Java for the boot test (java executable or install folder);
                                     must be the version the Minecraft version needs
                                     (default: found automatically among installed Javas)
              --bash <path>          bash for the boot test (default: Git Bash, then bash on PATH)
              --test-timeout <min>   minutes to wait for the server to finish loading (default: 15)
              --threads <n>          parallel downloads (default: 8)
              --verbose              echo all server output during the boot test
              --log <file>           also write everything shown on screen to this file (appends)
              --version              show the packer's version
              -h, --help             show this help
            """;

    /** The packer's version, from the VERSION file stamped in at build time. */
    static String version() {
        try (java.io.InputStream in = Main.class.getResourceAsStream("version.txt")) {
            return in == null ? "dev" : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
        } catch (java.io.IOException e) {
            return "dev";
        }
    }

    public static void main(String[] args) {
        int code;
        if (args.length == 1 && args[0].equals("--version")) {
            System.out.println("cf-server-packer " + version());
            System.exit(PackException.OK);
        }
        java.io.OutputStream logFile = startLog(args);
        if (logFile == null) System.out.println("cf-server-packer " + version());
        try {
            Options o = Options.parse(args);
            if (o == null) {
                System.out.print(USAGE);
                code = PackException.OK;
            } else {
                new Packer(o).run();
                code = PackException.OK;
            }
        } catch (PackException e) {
            System.err.println();
            System.err.println("ERROR: " + e.getMessage());
            if (e.exitCode == PackException.USAGE) System.err.println("Run with --help for usage.");
            code = e.exitCode;
        } catch (Exception e) {
            System.err.println();
            System.err.println("ERROR (unexpected): " + e);
            e.printStackTrace();
            code = PackException.UNEXPECTED;
        }
        if (logFile != null) {
            System.out.println("[" + java.time.LocalDateTime.now().withNano(0) + "] finished with exit code " + code);
            System.out.flush();
            System.err.flush();
            try {
                logFile.close();
            } catch (java.io.IOException ignored) {
                // nothing more to do
            }
        }
        System.exit(code);
    }

    /** If --log <file> is given, copies everything printed to stdout/stderr into that file. */
    private static java.io.OutputStream startLog(String[] args) {
        String path = null;
        for (int i = 0; i + 1 < args.length; i++) if (args[i].equals("--log")) path = args[i + 1];
        if (path == null) return null;
        try {
            Path p = Path.of(path).toAbsolutePath();
            if (p.getParent() != null) java.nio.file.Files.createDirectories(p.getParent());
            java.io.OutputStream file = new java.io.BufferedOutputStream(java.nio.file.Files.newOutputStream(p,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND));
            System.setOut(tee(System.out, file));
            System.setErr(tee(System.err, file));
            System.out.println("[" + java.time.LocalDateTime.now().withNano(0) + "] cf-server-packer " + version() + ", log " + p);
            return file;
        } catch (java.io.IOException | RuntimeException e) {
            System.err.println("Warning: cannot write log file " + path + ": " + e.getMessage());
            return null;
        }
    }

    private static java.io.PrintStream tee(java.io.PrintStream console, java.io.OutputStream file) {
        java.io.OutputStream both = new java.io.OutputStream() {
            @Override
            public void write(int b) throws java.io.IOException {
                synchronized (file) { console.write(b); file.write(b); }
            }

            @Override
            public void write(byte[] b, int off, int len) throws java.io.IOException {
                synchronized (file) { console.write(b, off, len); file.write(b, off, len); }
            }

            @Override
            public void flush() throws java.io.IOException {
                synchronized (file) { console.flush(); file.flush(); }
            }
        };
        return new java.io.PrintStream(both, true, console.charset());
    }

    /** Parsed command line. */
    static final class Options {
        String modpack;
        String apiKey;
        /** Where the key came from, for error messages. */
        String apiKeySource;
        /** What normalizeKey changed, or null. */
        String apiKeyNote;
        Path clientOnly = Path.of("clientonly.txt");
        String clientOnlyUrl = ClientOnly.DEFAULT_URL;
        Path output = Path.of("output");
        Path workDir = Path.of("work");
        boolean keepWork;
        boolean resume;
        boolean allowMissing;
        Path blockedDir = Path.of("blocked-mods");
        Path downloadsDir = BlockedMods.defaultDownloads();
        boolean noCdn;
        String memory = "4G";
        String java;
        String bash;
        Duration testTimeout = Duration.ofMinutes(15);
        int threads = 8;
        boolean verbose;

        /** Returns null when help was requested. */
        static Options parse(String[] args) {
            Options o = new Options();
            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                switch (a) {
                    case "-h", "--help" -> { return null; }
                    case "--api-key" -> o.apiKey = value(args, ++i, a);
                    case "--clientonly" -> o.clientOnly = Path.of(value(args, ++i, a));
                    case "--clientonly-url" -> o.clientOnlyUrl = value(args, ++i, a);
                    case "--output" -> o.output = Path.of(value(args, ++i, a));
                    case "--work-dir" -> o.workDir = Path.of(value(args, ++i, a));
                    case "--keep-work" -> o.keepWork = true;
                    case "--resume" -> o.resume = true;
                    case "--allow-missing" -> o.allowMissing = true;
                    case "--blocked-dir" -> o.blockedDir = Path.of(value(args, ++i, a));
                    case "--downloads-dir" -> o.downloadsDir = Path.of(value(args, ++i, a));
                    case "--no-cdn" -> o.noCdn = true;
                    case "--memory" -> {
                        o.memory = value(args, ++i, a).toUpperCase();
                        if (!o.memory.matches("\\d+[MG]")) usage("--memory must look like 4G or 4096M");
                    }
                    case "--java" -> o.java = value(args, ++i, a);
                    case "--bash" -> o.bash = value(args, ++i, a);
                    case "--test-timeout" -> o.testTimeout = Duration.ofMinutes(positive(value(args, ++i, a), a));
                    case "--threads" -> o.threads = positive(value(args, ++i, a), a);
                    case "--verbose" -> o.verbose = true;
                    case "--log" -> value(args, ++i, a); // handled in main()
                    default -> {
                        if (a.startsWith("-")) usage("Unknown option " + a);
                        if (o.modpack != null) usage("Only one modpack per run (got '" + o.modpack + "' and '" + a + "')");
                        o.modpack = a;
                    }
                }
            }
            if (o.modpack == null) usage("Missing <modpack> link or project id");
            o.apiKeySource = "--api-key";
            if (o.apiKey == null || o.apiKey.isBlank()) {
                o.apiKey = System.getenv("CURSEFORGE_API_KEY");
                o.apiKeySource = "the CURSEFORGE_API_KEY environment variable";
            }
            if (o.apiKey == null || o.apiKey.isBlank()) {
                usage("No CurseForge API key: pass --api-key or set CURSEFORGE_API_KEY"
                        + (o.apiKey == null ? "" : " (CURSEFORGE_API_KEY is set but contains only spaces)"));
            }
            String cleaned = CurseForge.normalizeKey(o.apiKey);
            if (!cleaned.equals(o.apiKey)) {
                boolean spaces = !o.apiKey.strip().equals(o.apiKey);
                boolean quotes = cleaned.length() < o.apiKey.strip().length();
                o.apiKeyNote = (spaces && quotes ? "spaces and surrounding quotes" : quotes ? "surrounding quotes" : "spaces")
                        + " were removed from it";
                o.apiKey = cleaned;
            }
            return o;
        }

        private static String value(String[] args, int i, String flag) {
            if (i >= args.length) usage(flag + " needs a value");
            return args[i];
        }

        private static int positive(String v, String flag) {
            try {
                int n = Integer.parseInt(v);
                if (n > 0) return n;
            } catch (NumberFormatException ignored) {
                // fall through
            }
            usage(flag + " must be a positive whole number");
            return 0;
        }

        private static void usage(String msg) {
            throw new PackException(PackException.USAGE, msg);
        }
    }
}
