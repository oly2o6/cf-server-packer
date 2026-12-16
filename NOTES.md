# Decisions to review

Choices made while building cf-server-packer that the brief did not settle. Each one is
easy to change; say which you want different.

## Choosing the file

1. **Release preferred.** Server-pack files are filtered out, then the newest file with
   releaseType 1 (Release) by `fileDate` is taken. Beta/alpha files are used only when the
   pack has no Release at all, even if a beta is much newer than the last Release.
2. **No server pack on the newest file: use that file's own client zip.** If the newest
   Release has no `serverPackFileId`, its client zip is built into a server. An older
   file's server pack is never used instead, so the zip always matches the newest version.
3. **Pinned server-pack link.** A `/files/<id>` link that points at a server-pack file is
   redirected to its parent client file (`parentProjectFileId`), which then follows the
   normal path (and uses that server pack).
4. **Server packs in CurseForge format.** A server pack whose `manifest.json` is a
   CurseForge manifest (`manifestType: minecraftModpack`, or every `files` entry has a
   `projectID` and `fileID`) is treated like a client zip (overrides + downloads). Any
   other server pack is used as-is, after unwrapping a single top-level folder if
   everything is inside one. (Seen in the wild: a ready server folder with a
   `manifest.json` that is just a list of file paths.)
5. **Version and loader always come from the client zip's manifest**, even when a server
   pack is used, as the brief asked. The modpack name in the zip comes from the CurseForge
   project name.

## Downloading

6. **Optional mods are skipped.** Manifest entries with `required: false` are not
   downloaded.
7. **Blocked downloads** (`downloadUrl` is null, because the author disabled third-party
   downloads). The original brief said not to work around these; you later asked for
   them to be fetched automatically so packs are never missing mods. A blocked file that
   matches clientonly is skipped. Every other one is tried in this order, and every
   source must match CurseForge's SHA-1 for the file:
   1. **The blocked-mods folder** (`--blocked-dir`, default `./blocked-mods`): files you
      downloaded by hand from curseforge.com, kept and reused for every later pack.
   2. **Your Downloads folder** (`--downloads-dir`, default `~/Downloads`): a file with the
      exact name is checked and copied into the blocked-mods folder for next time.
   3. **Modrinth**: if the author published the byte-identical jar there (looked up by
      SHA-1), it is downloaded from Modrinth. This respects the author's choice.
   4. **The CurseForge CDN** (`edge.forgecdn.net/files/<id/1000>/<id%1000>/<name>`, then
      `mediafilez.forgecdn.net`): on by default, `--no-cdn` turns it off. **This bypasses the
      author's opt-out and is against the CurseForge API terms your key is issued under**;
      CurseForge could revoke the key, and authors who opted out did so on purpose. Each
      file fetched this way is named in the output so you can see which ones they were.
   Anything still missing is listed with its browser download link, and the run stops
   with exit code 4 before the boot test, unless `--allow-missing`. With
   `--allow-missing` the boot test still runs and must pass.
8. **Files that no longer exist on CurseForge** (file id missing from the bulk lookup) go
   straight to the missing list (no CDN guess without a file name).
9. **Destination by project class:** mods (class 6) to `mods/`; data packs (class 6945) to
   `datapacks/` at the server root (a guess at what the CurseForge app does; datapacks in
   that folder only load if the pack has a global-datapack mod, so check this against a
   pack that uses them); resource packs (12) and shader packs (6552) are not downloaded;
   any other class goes to `mods/` with a warning.
10. **Download URLs:** the file-name part is percent-encoded unless it already contains
    `%XX` escapes. Each download is retried up to 4 times with back-off; SHA-1 (algo 1) is
    verified when CurseForge provides it, and a mismatch counts as a failed attempt. Any
    download still failing after retries stops the run (exit 3). 8 parallel downloads by
    default (`--threads`).

## clientonly

11. **Matching rules** (case-insensitive, against the jar file name). The brief asked that
    a line without wildcards match the whole file name. That still holds for lines ending
    in `.jar`. Your list of client-only mods is mod names, though, so a line with no
    wildcard and no `.jar` is a **mod name**, an implicit "name, then anything" wildcard:
    it matches file names that start with the name followed by `-`, `_`, `+`, `.`, a
    space, a digit or the end (`sodium` matches `sodium-fabric-0.5.jar` and
    `sodium1.20.jar`, not `sodiumextra-1.0.jar` or `xsodium-1.0.jar`). Separators are
    ignored on both sides, because list names and jar names often differ only in them
    (`auto-third-person` vs `autothirdperson-1.2.0.jar`, `beehivetooltips` vs
    `beehive-tooltips-1.1.0.jar`). A mod name that already ends in a separator (`cwb-`)
    matches anything starting with it. `*`/`?` lines are globs over the whole name.
    It is deliberately **not** a plain `name*` prefix: checked against real CurseForge and
    Modrinth jars, `bao*` would remove `baobabtree` (a server mod), `nebs*` would remove
    `NebsConfigLib`, `skybox*` would remove `skyboxify`, `fw*`/`sf*` would remove anything
    starting with those letters (e.g. `sfm`, Super Factory Manager). To catch a jar whose
    name continues with letters (e.g. `BlockprintsMod-1.0.jar`), add a wildcard line such
    as `blockprints*`.
12. **Only top-level jars in `mods/`** are checked for deletion; sub-folders of `mods/`
    are left alone. Manifest files going to `datapacks/` are not checked.
13. **The shipped `clientonly.txt` is live, not just an example:** it is the default
    `--clientonly` file and holds your list of about 450 client-only mod names, plus 3D
    Skin Layers, Zoomify and Toast Control from the first version. Your
    `*Hide Key Binding` became `*Hide Key Binding*` (with only a leading `*` it could
    never match a name ending in `.jar`), and the duplicate `boatiview` was dropped.
    Libraries in the list (`boxlib`, `mafglib`, `tlib`, `toadlib`, `renderlib`,
    `transliterationlib`, `watermedia`, ...) are removed too; if a server-side mod in some
    pack needs one, that pack's boot test fails and the library needs taking off the list.
14. **clientonly is not applied to the client-only *folders*.** `resourcepacks/`,
    `shaderpacks/` and `options.txt` are always removed regardless of the list; further
    paths come from its `remove:` lines (item 40).

## Server files

15. **The loader is installed at pack time** (changed in 1.0.5; it used to install on
    first start). The zip must be runnable as it is and recognisable by the hosting
    system, so the official installer runs into the server folder during packing:
    Forge/NeoForge `--installServer`, Fabric's installer `server ... -downloadMinecraft`,
    Quilt's `install server ... --download-server`. The zip then holds `libraries/`, the
    Minecraft server jar and the launch jar or args files, and starts without internet
    access to Mojang/Forge/Fabric servers. The installer runs with the Java the pack needs
    (the same one as the boot test) and its output goes to `<work>/loader-install.log`;
    a failed install stops the run with exit 3 and its last lines. The installer jar, its
    `*installer*.log`, and the `run.sh` / `run.bat` / `user_jvm_args.txt` it writes (if
    the pack didn't ship them) are deleted, so `start.sh` / `start.bat` / `jvm_args.txt`
    are the only launch files. The launch target is read from what the installer left:
    the args file if present, else a `forge-*.jar` (preferring `-shim`, then
    `-universal`); if neither exists the run stops rather than zipping an unstartable
    server. Zips are larger (the libraries add roughly 30-80 MB).
16. **4G default memory**, written as both `-Xms4G` and `-Xmx4G` in `jvm_args.txt`
    (`--memory` changes both). `start.sh` reads that file in the shell rather than with
    `@jvm_args.txt`, because Java 8 does not support `@argfiles`.
17. **The pack's own start scripts are removed** (since 1.0.6): every `.sh` and `.bat` file
    in the server-folder root (`startserver.sh`, `run.bat`, `install_java.sh`, ...) is
    deleted before the loader is installed, so the generated `start.sh` / `start.bat` are
    the only scripts and the hosting system can't pick the wrong one. Scripts in subfolders,
    `.ps1` files and settings files such as `user_jvm_args.txt` or `variables.txt` stay.
18. **start.sh is marked executable in the zip.** The brief expected it could not be:
    `java.util.zip` indeed cannot set unix permissions, but the JDK's zip *file system*
    can (`enablePosixFileAttributes`), so the zip stores `rwxr-xr-x` for every `*.sh`
    file and `rw-r--r--` for other files. `bash start.sh` works either way, and
    extractors that ignore unix permissions (e.g. Windows Explorer) will drop the bit.
19. **Installer versions:** the Forge installer for 1.7-1.9 is found by trying the
    `<mc>-<forge>-<mc>` artifact name if `<mc>-<forge>` is not found. Fabric uses the
    newest stable Fabric installer; Quilt the newest released Quilt installer. Both
    scripts are generated: `start.sh` (LF) and `start.bat` (CRLF), reading the same
    `jvm_args.txt` (start.bat with `for /f eol=#`, so comment lines are skipped).
20. **NeoForge for 1.20.1** comes from `net/neoforged/forge/1.20.1-<v>`; every other
    Minecraft version from `net/neoforged/neoforge/<v>`. A loader id like
    `neoforge-1.20.1-47.1.106` has the Minecraft prefix stripped.
21. **Windows Java from bash.** Modern Forge/NeoForge's `unix_args.txt` uses `:` classpath
    separators, which a Windows `java.exe` rejects (the boot test on a Windows packer runs
    Windows Java through Git Bash or WSL). So `start.sh` switches to the installer's
    `win_args.txt` when `$JAVA` ends in `.exe`. On a Linux host nothing changes.
22. **eula.txt** is written with `eula=true` (as requested), overwriting any copy in the
    pack.

## Boot test

23. **Exact Java major version required** (8 below 1.17, 17 for 1.17-1.20.4, 21 for
    1.20.5+, and 25 for the year-based 26.x versions; that last one is an assumption).
    A newer Java that might also work is rejected, to keep zips tested on the version
    customers should run. The check happens before mod downloads, so a wrong Java fails
    fast.
24. **Java resolution:** `--java` (a binary or a JDK folder) if given. Otherwise the packer
    looks through `JAVA_HOME`, `PATH` and the usual install folders (Oracle, Temurin,
    Microsoft, Zulu, Corretto, BellSoft, Semeru, `~/.jdks`, `/usr/lib/jvm`) and takes the
    first one of the exact version needed, so colleagues never pick a Java by hand. It is
    passed to `start.sh` as `$JAVA`.
25. **pack.bat** (the colleague entry point, replacing run.ps1): prompts for the link,
    builds the jar on first run, asks for the API key if none is set and offers to save
    it with `setx` (user environment), logs each run to `logs\pack_<date>_<time>.log` via
    the packer's `--log` option, opens `output\` on success, and offers to pack another.
    The key is never written to the log.
26. **bash resolution on Windows:** Git Bash first, then `bash.exe` on PATH (usually WSL).
    With WSL, the Windows Java is forwarded with `WSLENV=JAVA/p` so no Linux Java is
    needed. `--bash` overrides.
27. **The test copy gets a free random port** in its `server.properties` so it cannot
    clash with a server already running on the packing machine. The original folder (and
    so the zip) keeps the pack's own `server.properties`, or none.
28. **Pass criteria:** a line containing `Done (`, then `stop` sent on stdin, then exit
    code 0 within 3 minutes. Load timeout 15 minutes by default (`--test-timeout`); the
    first boot includes world generation (the loader is already installed).
29. **On failure** the last 80 lines are printed, the full log is at
    `<work>/boot-test.log`, and the whole work folder (including the test copy) is kept.
    The packer deletes the test copy only after a pass.
30. **Server output** is not echoed by default (modpacks print thousands of lines); a
    progress line appears every 30 s. `--verbose` echoes everything.

## Zip

31. **Name sanitising:** `<ModpackName>_<version>.zip`. Whitespace runs become `-`; any
    character outside `A-Z a-z 0-9 . _ -` is dropped (so accents, brackets and `+`
    disappear); repeated hyphens collapse; leading/trailing `-` and `.` are trimmed; an
    empty result becomes `unknown`. Version is the manifest `version`; if that is empty,
    the file's display name with a trailing `.zip` and a leading copy of the pack name
    removed; if nothing is left, the CurseForge file id. (A real pack had an empty
    manifest version and a display name equal to the pack name plus `.zip`, which gave
    `Name_Name.zip.zip`; it is now `Name_9473431.zip`.) The modpack name is the
    CurseForge project name. An existing zip with the same name is replaced.
32. **Work folder:** each run starts from an empty `<work-dir>/<slug>-<fileId>/`. Nothing is
    cached between runs. After success it is deleted (and `<work-dir>` too if then empty)
    unless `--keep-work`. A failed run keeps it, and `--resume` continues from it (item 46).
33. **Only one modpack per run.** Run the jar once per pack for batch jobs.

## Payload folder and shared list

34. **Payload values** (matched against your Dimensional Cultivation entry):
    - Slug, Title, Subtitle: the CurseForge slug, name and summary (runs of spaces
      collapsed; CurseForge's "All the Mods 10: To the Sky   ATM10SKY" has three).
    - Description: the opening of the CurseForge description. Leading headings (short
      lines without sentence punctuation, like the pack name) are skipped, then prose
      paragraphs are joined until about 300 characters, stopping at a list or heading.
      For Dimensional Cultivation this gives exactly the text in your form. The whole
      description is kept in `description_full.txt`.
    - Developer: the CurseForge author names, comma-separated.
    - Release Date: the project's creation date on CurseForge, MM/DD/YYYY (UTC). That is
      07/26/2026 for Dimensional Cultivation, as in your form; the newest file's date
      would have been 12/14/2026.
    - Tags: CurseForge's categories as they are. They can include tags your form doesn't
      use (Dimensional Cultivation also has "Quests").
    - Setup Notes: left empty. Hero and Spotlight images: not produced, as asked.
    - Icon Image: `icon.webp`, the CurseForge logo centre-cropped to a square and scaled to
      400x400 (halving steps, then bicubic). It is lossless WebP from a small built-in
      encoder (subtract-green and predictor transforms, Huffman-coded literals; no
      LZ77 or colour cache), so the packer still needs no libraries. Files are about
      100-250 KB, roughly two thirds the size of the PNG and bigger than `cwebp` would
      make. Chrome decodes them pixel-identical to the PNG. If the logo can't be decoded
      (Java reads PNG, JPEG, GIF and BMP, not WebP), the thumbnail is tried; failing
      that, the original file is kept as `icon.<ext>` with a warning.
35. **Theme rules:** yellow when the name contains "All the Mods" or "ATM<number>", or an
    author is ATMTeam/AllTheMods; blue when the name or an author mentions LunaPixel,
    Technic or Tekkit, the name has "FTB" as a word, or an author starts with FTB or is
    Feed The Beast; green otherwise.
36. **The payload is written only after a successful zip**, next to it in `output\`, and
    replaced if it already exists.
37. **Shared clientonly list:** fetched on every run from
    `https://raw.githubusercontent.com/oly2o6/cf-server-packer/main/clientonly.txt` with
    one 15-second attempt; a GitHub `blob` link is converted to the raw link. If it can't
    be fetched (offline, not found, or the reply looks like a web page), the local copy is
    used: `--clientonly` / `./clientonly.txt`, else the `clientonly.txt` beside the jar.
    The log says which was used. The fetched copy is not saved over the local one, so
    local edits are never overwritten. Because the repo is public, anyone can read the
    list (no secrets belong in it).
38. **pack.bat runs with `--verbose`**, so the whole Minecraft console from the boot test
    is shown and saved in the pack log (lines starting `  | `). Without `--verbose` only
    a progress line every 30 s is shown and the console is kept only in the work
    folder's `boot-test.log`, which is deleted after a successful run.

## Later additions

39. **Blocked modpacks.** When the modpack's own client zip or server pack has no download
    URL (third-party downloads disabled; 63 of the 500 most-downloaded packs at the time),
    it goes through the same chain as blocked mods (item 7): blocked-mods folder,
    Downloads, Modrinth, then the CurseForge CDN, checked against CurseForge's SHA-1.
    `--no-cdn` turns the CDN step off here too. If all fail, the run stops with exit 4 and
    the file's page link.
40. **`remove:` lines in clientonly.txt** name files or folders (relative to the server
    folder) to delete before zipping, e.g. `remove: config/fancymenu`. They live in the
    shared list so the team can add paths without a new jar. Paths that are absolute or
    contain `..` are ignored with a message. resourcepacks, shaderpacks and options.txt
    stay built in. Another copy of the packer that reads this list sees a `remove:` line
    as a mod name that matches no jar, so it is harmless there.
41. **Backup mods are on the clientonly list** (they are server mods, but hosting
    provides backups). Taken from a CurseForge search for "backup" with each mod's real
    jar name; it includes world, server and config backup mods. Gameplay mods that only
    mention backups (death/inventory restore such as Death Backup, Inventory Backups and
    DoomRecover; pet and dragon backups) are not included, and neither are generic names
    like `restore` or `recovery`. `worldbackup-*` is a wildcard because the plain name
    would also hit `world_backup.jar`, an unrelated horror mod.
42. **One loader installer per zip.** Server packs sometimes ship their own installer
    (ATM10: `neoforge-21.1.268-installer.jar`). Any `forge/neoforge/quilt/fabric ...
    installer*.jar`, `installer.jar` or Fabric server launcher in the server-folder root
    is deleted before the loader is installed. Since 1.0.5 (item 15) the zip contains no
    installer at all. The pack's own start scripts (`startserver.sh` etc.) still stay
    (item 17).
43. **Name check (exit 7).** After all files are in place (clientonly removal, `remove:`
    paths, loader files and scripts) and before the boot test, every file and folder name
    may only use `A-Z a-z 0-9 - _ . + ' & ( ) [ ] ! $ ,` and the plain space (`!`, `$` and `,` added in 1.0.5). Anything else
    (accented or non-Latin letters, emoji, `#`, `;`, `!`, `,`, `@`, `$`, `%`, `=`, `~`,
    `{}`, tabs and other control characters) fails the run with every offending path listed
    and the characters named. A rejected folder is listed once, not its contents. Nothing is
    renamed automatically: mods, quests and scripts can refer to files by name, so a rename
    could break the server silently. The set started as `A-Z a-z 0-9 - _ .` and was widened
    with the characters ATM10 8.7 uses (`+` in jar versions, spaces, `'`, `&`, brackets in
    kubejs folders and jar names), which you confirmed are fine. ATM10 8.7 and Into the
    Backrooms 2.0.9 now pass.
44. **Package versioning.** `VERSION` holds the version of the newest package (first:
    1.0.2). `package.ps1` bumps it *before* building, so every package gets a new
    number and the jar inside reports the same one (`--version`, first log line). Patch
    by default; `-Minor` / `-Major` for bigger changes. The script does not commit or tag:
    commit `VERSION` yourself. A jar built with `build.ps1` between packages carries the
    last packaged number (it is not a released package). Old zips in `dist\` are kept.
    The jar keeps its plain name inside the package because pack.bat looks for
    `cf-server-packer.jar`.
45. **Rejected API key (exit 8, was 3).** Measured against CurseForge: the right key gives
    200, with a trailing space too; the key in double quotes, the fragment PowerShell or
    bash double quotes leave (`$2a`, `$10`, `$Ab...` are read as empty variables, so a
    60-character key becomes about 30-50), and an old key of the right length all give
    403. So the key is trimmed and one pair of surrounding quotes is removed before use,
    and a 401/403 explains what it saw: the source (`--api-key` or the environment
    variable), length, and first and last 2 characters only (none under 10 characters).
    It then points at `$` quoting if the key is short or doesn't start with `$`, or at a
    regenerated key if it has the normal 60-character shape. An empty or blank key is
    caught earlier (exit 2). pack.bat offers to enter a new key after exit 8 and retries
    the same pack; before, a saved wrong key could only be fixed by hand in the Windows
    environment variables dialog. Network errors keep exit 3.
46. **Retry from the failed step (`--resume`).** Once the server folder is built, the run
    writes `progress.json` in its work folder: the project and file id, the stage reached
    (`assembled`, then `server-files` once the loader installer and start scripts are
    written) and any files still missing. `--resume` finds the stopped run of the same
    pack (the pinned file's folder, else the most recently changed one), skips every
    download, and repeats only:
    - the clientonly removal and `remove:` paths, so a list fix applies (a mod someone put
      back by hand that is on the list is removed again);
    - the missing-file check, if the run stopped there: a file now in the server folder
      with the right SHA-1, or now on the clientonly list, counts as fixed; the rest go
      through blocked-mods, Downloads, Modrinth and the CDN again. Files that no longer
      exist on CurseForge can't be checked, so a resume only warns about them;
    - the loader files and scripts, only if they weren't written yet (hand edits to
      start.sh or jvm_args.txt survive; `--memory` on a resume doesn't change them);
    - the name check, the boot test (always on a fresh copy of the server folder, so
      edits belong in `server/`, not `boot-test/`), the zip and the payload.
    A failure after the server folder is built ends with its path and the `--resume`
    hint. Failures before that (link, network, key, missing Java/bash found early) leave
    nothing worth keeping, so `--resume` then just runs from the beginning. pack.bat offers
    "R to retry" after exit 3, 4, 5, 6 and 7, and passes `--resume`; a normal run of the
    same pack still starts over and deletes the old work folder.
