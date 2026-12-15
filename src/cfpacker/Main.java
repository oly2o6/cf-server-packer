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
              --clientonly <path>    client-only patterns file (default: ./clientonly.txt; must exist)
              --output <dir>         where the zip goes (default: ./output)
              --work-dir <dir>       scratch folder (default: ./work)
              --keep-work            keep the work folder after a successful run
              --blocked-dir <dir>    files downloaded by hand for API-blocked mods (default: ./blocked-mods)
              --downloads-dir <dir>  also look here for hand-downloaded files (default: ~/Downloads)
              --no-cdn               don't fetch API-blocked files from the CurseForge CDN
              --allow-missing        zip even if some required files still could not be downloaded
              --memory <size>        heap for jvm_args.txt, e.g. 6G or 6144M (default: 4G)
              --java <path>          Java for the boot test (java executable or install folder);
                                     must be the version the Minecraft version needs
              --bash <path>          bash for the boot test (default: Git Bash, then bash on PATH)
              --test-timeout <min>   minutes to wait for the server to finish loading (default: 15)
              --threads <n>          parallel downloads (default: 8)
              --verbose              echo all server output during the boot test
              -h, --help             show this help
            """;

    public static void main(String[] args) {
        int code;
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
        System.exit(code);
    }

    /** Parsed command line. */
    static final class Options {
        String modpack;
        String apiKey;
        Path clientOnly = Path.of("clientonly.txt");
        Path output = Path.of("output");
        Path workDir = Path.of("work");
        boolean keepWork;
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
                    case "--output" -> o.output = Path.of(value(args, ++i, a));
                    case "--work-dir" -> o.workDir = Path.of(value(args, ++i, a));
                    case "--keep-work" -> o.keepWork = true;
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
                    default -> {
                        if (a.startsWith("-")) usage("Unknown option " + a);
                        if (o.modpack != null) usage("Only one modpack per run (got '" + o.modpack + "' and '" + a + "')");
                        o.modpack = a;
                    }
                }
            }
            if (o.modpack == null) usage("Missing <modpack> link or project id");
            if (o.apiKey == null || o.apiKey.isBlank()) o.apiKey = System.getenv("CURSEFORGE_API_KEY");
            if (o.apiKey == null || o.apiKey.isBlank()) {
                usage("No CurseForge API key: pass --api-key or set CURSEFORGE_API_KEY");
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
