#!/usr/bin/env bash
# Builds build/cf-server-packer.jar. Needs a JDK 21+ (javac and jar on PATH).
set -euo pipefail
cd "$(dirname "$0")"

rm -rf build
mkdir -p build/classes
find src -name '*.java' > build/sources.txt
javac --release 21 -encoding UTF-8 -Xlint:all -Werror -d build/classes @build/sources.txt
version="$(tr -d '[:space:]' < VERSION)"
printf '%s' "$version" > build/classes/cfpacker/version.txt
jar --create --file build/cf-server-packer.jar --main-class cfpacker.Main -C build/classes .
echo "Built build/cf-server-packer.jar (version $version)"
