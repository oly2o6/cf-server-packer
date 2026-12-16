package cfpacker;

/** A failure with a user-facing message and a process exit code (see README "Exit codes"). */
public class PackException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public static final int OK = 0;
    public static final int UNEXPECTED = 1;
    public static final int USAGE = 2;
    public static final int REMOTE = 3;
    public static final int MISSING_FILES = 4;
    public static final int ENVIRONMENT = 5;
    public static final int BOOT_TEST = 6;
    public static final int BAD_NAMES = 7;
    public static final int KEY_REJECTED = 8;

    public final int exitCode;

    public PackException(int exitCode, String message) {
        super(message);
        this.exitCode = exitCode;
    }

    public PackException(int exitCode, String message, Throwable cause) {
        super(message, cause);
        this.exitCode = exitCode;
    }
}
