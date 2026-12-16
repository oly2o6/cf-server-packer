# cf-server-packer

Turns a CurseForge modpack link into a uniform, boot-tested Minecraft server zip.

One command resolves the pack, downloads it like the CurseForge launcher does, removes
client-only content, adds the mod loader and a standard `start.sh`, boots the result once
to prove it starts and stops cleanly, and only then writes the zip.

Zero dependencies: plain Java, no build tool.

## Build

Needs a JDK 21 or newer (`javac` and `jar` on PATH). The output targets Java 21.

```powershell
.\build.ps1
```

```bash
./build.sh
```

Both produce `build/cf-server-packer.jar`, stamped with the version in `VERSION`
(`java -jar build/cf-server-packer.jar --version`; also the first line of every run and log).

### Colleague package

```powershell
powershell -ExecutionPolicy Bypass -File package.ps1
```

Every run bumps `VERSION` first (patch: 1.0.2 → 1.0.3; `-Minor` → 1.1.0; `-Major` → 2.0.0),
builds the jar with it, and writes `dist\cf-server-packer-<version>.zip` containing a
`cf-server-packer-<version>\` folder with `pack.bat`, `cf-server-packer.jar`,
`clientonly.txt` and `README.txt` (from [package/README.txt](package/README.txt)). It
refuses to overwrite an existing zip of the same version. Commit the changed `VERSION`
afterwards so the next package gets the next number.

## Quick start: pack.bat (Windows)

Double-click **`pack.bat`** and paste a CurseForge modpack link when asked. It works from a
source checkout (it builds `build\cf-server-packer.jar`) and from the colleague package
(`cf-server-packer.jar` next to it). [package/README.txt](package/README.txt) is the
instruction sheet shipped in that package.

- The first time, it builds the packer and asks for your CurseForge API key (it offers
  to save the key on the PC so you are only asked once).
- It finds the right Java for the pack by itself among the Javas installed on the PC.
- The server zip appears in `output\` (the folder opens when it's done).
- Everything shown on screen is also saved to `logs\pack_<date>_<time>.log`, including the
  full Minecraft server console from the boot test (pack.bat runs with `--verbose`). Send
  that file when asking for help with a failed pack.
- After most failures it asks **R to retry from the step that failed**: fix the problem
  (for example in the server folder the message names), press R, and it carries on with
  `--resume` without downloading the pack again, so manual fixes are kept.
- At the end it asks whether to pack another modpack.

The PC needs: a JDK 21 or newer (to build and run the packer), the Java version each pack
needs (8, 17, 21 or 25, see below), and Git Bash or WSL for the boot test.

## Usage

```
java -jar build/cf-server-packer.jar <modpack> [options]
```

`<modpack>` is one of:

- `https://www.curseforge.com/minecraft/modpacks/<slug>`: newest file (see "Which file" below)
- `https://www.curseforge.com/minecraft/modpacks/<slug>/files/<fileId>`: that exact file
- a numeric project id, e.g. `925200`

The CurseForge API key comes from `--api-key` or the `CURSEFORGE_API_KEY` environment
variable. Spaces and one pair of surrounding quotes pasted with it are removed. Keys
contain `$`, so in PowerShell and bash use single quotes; double quotes silently cut the
key short and CurseForge answers 403 (exit code 8):

```powershell
$env:CURSEFORGE_API_KEY = '<your key>'
java -jar build\cf-server-packer.jar https://www.curseforge.com/minecraft/modpacks/<slug>
```

### Options

| Option | Default | Meaning |
|---|---|---|
| `--api-key <key>` | env `CURSEFORGE_API_KEY` | CurseForge API key |
| `--clientonly-url <url>` | this repo's `clientonly.txt` on GitHub | Shared client-only list, fetched first on every run (`github.com/.../blob/...` links work too; `none` skips it). For a private repo set `CF_PACKER_GITHUB_TOKEN`. |
| `--clientonly <path>` | `./clientonly.txt`, else the one beside the jar | Local client-only list, used when the shared one can't be fetched. |
| `--output <dir>` | `./output` | Where the zip is written |
| `--work-dir <dir>` | `./work` | Scratch space; each run uses `<work-dir>/<slug>-<fileId>/` |
| `--keep-work` | off | Keep the work folder after a successful run |
| `--resume` | off | Continue a run that stopped after the server folder was built (exit 4, 5, 6 or 7), after fixing it by hand in `<work-dir>/<pack>-<fileId>/server/`. Nothing is downloaded again; the clientonly list is re-applied, the missing-file check, name check, boot test (on a fresh copy) and zip run again. With nothing to resume it is a normal run. pack.bat offers this after a failure |
| `--blocked-dir <dir>` | `./blocked-mods` | Hand-downloaded files for mods whose authors block API downloads; reused across runs |
| `--downloads-dir <dir>` | `~/Downloads` | Also look here for hand-downloaded files (copied into the blocked-mods folder) |
| `--no-cdn` | off | Don't fetch API-blocked files from the CurseForge CDN (see NOTES.md item 7) |
| `--allow-missing` | off | Zip even if some required mods still could not be downloaded |
| `--memory <size>` | `4G` | Heap written to `jvm_args.txt` (`-Xms`/`-Xmx`), e.g. `6G`, `6144M` |
| `--java <path>` | found automatically | Java used for the boot test: a `java` executable or a JDK/JRE folder. Must be the major version the pack needs. Without it, the packer checks `JAVA_HOME`, `PATH` and the usual install folders (Oracle, Temurin, Microsoft, Zulu, Corretto, BellSoft, Semeru, `~/.jdks`, `/usr/lib/jvm`) and uses the first Java of the right version. |
| `--log <file>` | none | Also write everything shown on screen to this file (appended) |
| `--bash <path>` | Git Bash, then `bash` on PATH | bash used to run `start.sh` in the boot test |
| `--test-timeout <min>` | `15` | Minutes to wait for the server to finish loading |
| `--threads <n>` | `8` | Parallel downloads |
| `--verbose` | off | Echo all server output during the boot test (otherwise a progress line every 30 s) |
| `-h`, `--help` | | Show help |

### Java version per Minecraft version

| Minecraft | Java |
|---|---|
| below 1.17 | 8 |
| 1.17 to 1.20.4 | 17 |
| 1.20.5 to 1.21.x | 21 |
| 26.x (year-based versions) | 25 |

Without `--java`, the packer picks an installed Java of exactly this version. It checks
before downloading the mods and stops with exit code 5 (naming the Javas it found) if
there is none, or if the `--java` you gave is a different version.

### Bash

The boot test runs the generated `start.sh` with bash, the same way a Linux host would.

- Linux/macOS: the system bash.
- Windows: Git Bash (from Git for Windows) if installed, otherwise `bash.exe` on PATH, which
  is normally WSL. With WSL the Windows Java you pass with `--java` is forwarded into WSL
  (via `WSLENV`), so no Java is needed inside the Linux distribution.

No working bash means exit code 5 and no zip.

## What it does

1. **Resolve** the slug with the CurseForge search API (modpack class only).
2. **Pick the file.** Server-pack files are ignored when listing. The newest *Release* by
   file date wins; only if the pack has no Release at all is the newest beta/alpha used.
   A pinned `/files/<id>` link uses that file (if it is itself a server pack, its parent
   client file is used).
3. **Read the client zip's `manifest.json`** for the Minecraft version and mod loader.
4. **Assemble the server folder.**
   - If the chosen file has a server pack, the server pack is used. A single wrapping
     top-level folder is unwrapped. If it is itself in CurseForge format (`manifest.json`
     with `files[]` plus overrides) it is handled like a client zip; otherwise it is used
     as-is.
   - Otherwise the client zip is used: its overrides are copied in and every required
     manifest file is downloaded (bulk-resolved, SHA-1 verified, parallel, with retries).
     Optional entries (`required: false`) are skipped. Resource packs and shader packs are
     never downloaded. Data packs go to `datapacks/`, everything else to `mods/`.
   - Files whose author has disabled third-party downloads (and that don't match the
     clientonly list) are fetched from, in order: the blocked-mods folder, your Downloads
     folder, Modrinth (the identical jar, matched by SHA-1), and the CurseForge CDN
     (unless `--no-cdn`; see [NOTES.md](NOTES.md) item 7 for why that one is a risk).
     Every source is checked against CurseForge's SHA-1. Anything still missing is listed
     with a browser download link, and the run stops before the boot test (exit code 4)
     unless `--allow-missing` is given.
   - The same chain is used for the modpack's own client zip or server pack when its
     author has disabled third-party downloads.

### Blocked mods by hand

When a blocked file can't be fetched automatically (or you run with `--no-cdn`), open the
printed link in a browser, download the file, and either drop it in `./blocked-mods/` or
just leave it in your Downloads folder, then rerun. Files in `blocked-mods/` are reused
by every later pack that needs the same file.
5. **Remove client-only things:** jars in `mods/` matching the clientonly list (whether
   from the manifest, the server pack or overrides; this includes backup mods), and
   `resourcepacks/`, `shaderpacks/`, `options.txt`, plus every path on a `remove:` line of
   the list (currently `config/fancymenu` and `kubejs/assets`).
6. **Install the loader and add server files:** the official Forge / NeoForge / Fabric /
   Quilt installer is run into the server folder (with the Java the pack needs), so the
   zip already holds `libraries/`, the Minecraft server jar and the loader's launch files;
   every `.sh` / `.bat` the pack shipped in the folder root is removed first, so the
   generated scripts are the only ones. The installer is then deleted, along with any installer the server pack shipped and the
   installer's own `run.sh` / `run.bat` / `user_jvm_args.txt`. Then `start.sh`,
   `start.bat`, `jvm_args.txt`, and `eula.txt` with `eula=true` (the EULA is accepted on
   your behalf). The installer's output is in `<work>/loader-install.log`.
7. **Name check, then boot test:** every file and folder name in the server must use only
   `A-Z a-z 0-9 - _ . + ' & ( ) [ ] ! $ ,` and spaces; otherwise the run stops before the boot test with exit code 7 and
   lists each offending path with its bad characters. Then the folder is copied to `<work>/boot-test/`, the copy's
   `server.properties` gets a free port, and `start.sh` is run. When the server prints
   `Done (` the packer sends `stop` and requires exit code 0. A crash, a timeout or a
   non-zero exit stops the run (exit code 6), prints the end of the log, and keeps the
   copy and `boot-test.log` for debugging. The original folder is never touched by the
   test. The copy is deleted after a pass.
8. **Zip** the folder's contents (at the zip root) to
   `<output>/<ModpackName>_<version>.zip`. The work folder is then deleted unless
   `--keep-work`.
9. **Payload folder** `<output>/<ModpackName>_payload/` (not zipped), for the resource
   library: `payload.txt` and `payload.json` with Slug, Title, Subtitle, Description,
   Developer, Release Date (MM/DD/YYYY), Theme, Tags and Setup Notes (empty), plus
   `icon.webp` (the CurseForge logo, centre-cropped and scaled to 400x400) and
   `description_full.txt`. Hero and Spotlight
   images are not produced. Theme: yellow for All the Mods packs, blue for LunaPixel,
   Technic/Tekkit and FTB packs, green otherwise.

### The generated server

```
start.sh        Linux/macOS: bash start.sh   (also marked executable in the zip)
start.bat       Windows: double-click or run start.bat
jvm_args.txt    JVM flags, one per line (default -Xms4G / -Xmx4G); read by both scripts
eula.txt        eula=true
libraries/      the installed loader and Minecraft libraries
forge-*.jar | fabric-server-launch.jar + server.jar | quilt-server-launch.jar + server.jar
mods/, config/, ... from the pack
```

The loader is fully installed: the scripts only launch the server, with no download or
install on first start. Set `JAVA` to choose the Java binary:

```bash
JAVA=/usr/lib/jvm/java-21/bin/java bash start.sh
```

```bat
set JAVA=C:\Program Files\Java\jdk-21\bin\java.exe
start.bat
```

Modern Forge (1.17+) and NeoForge launch through `@libraries/.../unix_args.txt`
(`win_args.txt` in start.bat); older and 1.20.3+ Forge launch their `forge-*.jar`, Fabric
and Quilt their server launcher.

## The clientonly file

One entry per line, matched case-insensitively against jar **file names** in `mods/`.
`#` starts a comment; blank lines are ignored. There are three kinds of line:

| Line | Kind | Matches |
|---|---|---|
| `sodium` | mod name (no wildcard, no `.jar`) | file names starting with `sodium` followed by `-`, `_`, `+`, `.`, a space, a digit or the end: `sodium-fabric-0.5.11.jar`, `Sodium_1.0.jar`, `sodium1.20.jar`; **not** `sodiumextra-1.0.jar`. Separators are ignored on both sides, so `auto-third-person` matches `autothirdperson-1.2.0.jar`. |
| `cwb-` | mod name ending in a separator | anything starting with `cwb-` |
| `OptiFine_1.12.2_HD_U_G5.jar` | exact file name (ends in `.jar`) | only that file |
| `*zoom*` | wildcard (`*` any characters, `?` one) | the whole file name against the pattern |

Mod names are the usual way to list a mod: add the first part of its jar name, before the
version.

The file must exist (exit code 2 otherwise); an empty file is fine. See the shipped
[clientonly.txt](clientonly.txt) for a starting list.

## Exit codes

| Code | Meaning |
|---|---|
| 0 | Zip written (or `--help`) |
| 1 | Unexpected internal error (stack trace printed) |
| 2 | Usage error: bad arguments, no API key, clientonly file missing, link not a modpack |
| 3 | CurseForge / network error: API rejected the key, pack or file not found, a download failed after retries |
| 4 | Required files whose authors block API downloads could not be found in the blocked-mods folder, Downloads, Modrinth or the CDN (listed with download links); download them by hand, add them to clientonly, or rerun with `--allow-missing` |
| 5 | Environment: no working bash, or no Java of the required version |
| 6 | Boot test failed: crash, timeout, or non-zero exit after `stop` |
| 7 | A file or folder name in the server uses a character other than `A-Z a-z 0-9 - _ . + ' & ( ) [ ]` and space (each one is listed, relative to the server folder, with the characters at fault). Checked before the boot test; nothing is zipped |
| 8 | CurseForge rejected the API key (HTTP 401/403). The message says where the key came from, its length and first/last 2 characters (never the whole key), and whether it looks cut short by `$` expansion or simply old. pack.bat then offers to enter a new key |

Nothing is zipped for any non-zero exit code.

See [NOTES.md](NOTES.md) for the design decisions behind the behaviour above.
