cf-server-packer
================

Turns a CurseForge modpack link into:
  - a tested Minecraft server zip              output\<ModpackName>_<version>.zip
  - a resource library payload folder          output\<ModpackName>_payload\

The version is in this folder's name (cf-server-packer-<version>) and on the
first line of every log. A newer package always has a higher version.

WHAT'S IN THIS FOLDER
  pack.bat               double-click this to use the packer
  cf-server-packer.jar   the packer itself
  clientonly.txt         backup copy of the client-only mod list (see below)
  README.txt             this file

ONE-TIME SETUP (per PC)
  1. Java 21 or newer, to run the packer.
     Download Eclipse Temurin 21 (JDK) from https://adoptium.net and install it.
  2. The Java version(s) the modpacks need for the boot test:
        Minecraft below 1.17       -> Java 8
        Minecraft 1.17 to 1.20.4   -> Java 17
        Minecraft 1.20.5 to 1.21.x -> Java 21
        Minecraft 26.x             -> Java 25
     Install them from https://adoptium.net as well. The packer finds them by itself.
  3. bash, for the boot test: Git for Windows (https://git-scm.com/download/win)
     or WSL (run "wsl --install" in an admin PowerShell, then restart).
  4. A CurseForge API key. pack.bat asks for it the first time and can save it
     on the PC so you are not asked again.

HOW TO USE
  1. Double-click pack.bat.
  2. Paste the modpack's CurseForge link, e.g.
        https://www.curseforge.com/minecraft/modpacks/dimensional-cultivation
     and press Enter. To pack an older version, use that file's link
     (it ends in /files/<number>).
  3. Wait. It downloads the pack, removes client-only mods, boots the server
     once to prove it starts and stops cleanly, then writes the zip and the
     payload folder. A typical pack takes a few minutes.
  4. When it says DONE, the "output" folder opens.
  5. It asks if you want to pack another modpack.

THE PAYLOAD FOLDER (output\<ModpackName>_payload\)
  payload.txt            the resource library fields, ready to copy:
                         Slug, Title, Subtitle, Developer, Release Date, Theme,
                         Tags, Setup Notes (left empty), Icon Image, Description
  payload.json           the same fields as JSON
  icon.webp              the pack's CurseForge icon as a 400x400 WebP, for "Icon Image"
                         (non-square logos are cropped to the centre)
  description_full.txt   the pack's full CurseForge description
  Hero and Spotlight images are not included.

  Where the values come from:
    Slug, Title, Subtitle  the CurseForge project's slug, name and summary
    Description            the opening paragraphs of the CurseForge description
                           (the full text is in description_full.txt)
    Developer              the CurseForge project's author(s)
    Release Date           the date the project was created on CurseForge (MM/DD/YYYY)
    Tags                   the CurseForge categories
    Theme                  yellow for All the Mods packs; blue for LunaPixel,
                           Technic/Tekkit and FTB packs; green for everything else
  Check them before publishing: they are a starting point, not a final copy.

THE CLIENT-ONLY MOD LIST
  Every run first downloads the shared list from
    https://github.com/oly2o6/cf-server-packer/blob/main/clientonly.txt
  so everyone always uses the latest version. If GitHub can't be reached, the
  clientonly.txt in this folder is used instead (the log says which one).
  To change the list for everyone, edit it on GitHub.
  It holds:
    - client-only mods and backup mods (removed from the server), one name per line
    - "remove:" lines: files or folders deleted from the server before zipping,
      e.g.  remove: config/fancymenu
  The comments at the top of the file explain the line formats.

MODPACKS WITH THIRD-PARTY DOWNLOADS DISABLED
  These work like any other pack: the packer fetches the pack file (and any
  blocked mods) by itself. If it ever can't, it prints the file's link:
  download it in a browser, put it in the "blocked-mods" folder next to
  pack.bat (or just leave it in your Downloads folder), and run again.

LOGS
  Everything shown on screen is saved to logs\pack_<date>_<time>.log, including
  the full Minecraft server console from the boot test (the lines starting with
  "  | "). Send that file when asking for help with a pack that failed.

IF IT FAILS
  The message above "FAILED" says why, and for most problems pack.bat then asks:
     Press R to retry from the step that failed, or N to stop
  Fix the problem first (the window can stay open), then press R. The pack is
  not downloaded again, so anything you changed by hand is kept.
  The message names the server folder to fix things in, e.g.
     work\<pack>-<number>\server\
  Change files there: remove or replace a mod in its "mods" folder, rename a
  file, or put a missing mod in it. Don't edit the "boot-test" folder next to
  it; the boot test always runs again on a fresh copy of "server".
  Retrying also re-applies the client-only list, so adding a mod to the list
  on GitHub and pressing R removes it too.

  The most common problems:
  - Not a modpack link           use the modpack's page on curseforge.com
  - Java N is needed             install that Java version (see setup step 2)
  - no working bash              install Git for Windows or WSL (setup step 3)
  - mods could not be downloaded open the printed links in a browser, download
                                 the files into the "blocked-mods" folder, press R
  - boot test failed             usually a client-only mod crashing the server;
                                 delete it from the server folder's mods (or add
                                 it to the client-only list on GitHub), press R
  - CurseForge rejected the      the message says the key's length and what looks
    API key (exit code 8)        wrong. pack.bat offers to enter a new key. To
                                 change or remove a saved key by hand: Start ->
                                 "Edit environment variables for your account" ->
                                 CURSEFORGE_API_KEY. Never set it with double quotes
                                 in PowerShell or bash: the $ parts get lost.
  - file or folder names         a name uses something other than A-Z a-z 0-9
    (exit code 7)                - _ . + ' & ( ) [ ] ! $ , and space (e.g. an accent,
                                 #, ; or emoji). Every one is listed with the
                                 character at fault.
