#!/bin/sh
# Usage:  sh run.sh build                 compile the C++ and Java engines into build/
#         sh run.sh LANG DOCS < COMMANDS   run one engine (LANG = cpp | java | python)
set -eu
cd "$(dirname "$0")"
build() {
    mkdir -p build/java
    g++ -std=c++20 -O2 -ffp-contract=off -o build/search cpp/search.cpp
    javac -d build/java java/Search.java
}
case "${1:-}" in
    build) build ;;
    cpp) [ -x build/search ] || build; exec build/search "$2" ;;
    java) [ -f build/java/Search.class ] || build; exec java -cp build/java Search "$2" ;;
    python) exec python3 python/search.py "$2" ;;
    *) echo "usage: sh run.sh build | sh run.sh cpp|java|python DOCS < COMMANDS" >&2; exit 2 ;;
esac
