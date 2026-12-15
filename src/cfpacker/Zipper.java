package cfpacker;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** Zips a folder's contents at the zip root, marking start.sh executable. */
public final class Zipper {
    private static final Set<PosixFilePermission> FILE = PosixFilePermissions.fromString("rw-r--r--");
    private static final Set<PosixFilePermission> EXEC = PosixFilePermissions.fromString("rwxr-xr-x");

    private Zipper() {}

    public static void zip(Path srcDir, Path zipFile) throws IOException {
        Files.createDirectories(zipFile.toAbsolutePath().getParent());
        Files.deleteIfExists(zipFile);
        Path tmp = zipFile.resolveSibling(zipFile.getFileName() + ".tmp");
        Files.deleteIfExists(tmp);
        URI uri = URI.create("jar:" + tmp.toAbsolutePath().toUri());
        // the JDK zip file system can store unix permissions in the entries' external attributes
        try (FileSystem zfs = FileSystems.newFileSystem(uri, Map.of("create", "true", "enablePosixFileAttributes", "true"))) {
            List<Path> all;
            try (Stream<Path> s = Files.walk(srcDir)) {
                all = s.sorted().toList();
            }
            for (Path p : all) {
                String rel = srcDir.relativize(p).toString().replace('\\', '/');
                if (rel.isEmpty()) continue;
                Path target = zfs.getPath("/" + rel);
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                    Files.setPosixFilePermissions(target, EXEC);
                } else {
                    Files.copy(p, target);
                    Files.setPosixFilePermissions(target, rel.endsWith(".sh") ? EXEC : FILE);
                }
            }
        }
        Files.move(tmp, zipFile);
    }
}
