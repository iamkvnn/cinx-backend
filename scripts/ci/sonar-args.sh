#!/usr/bin/env bash
# SonarCloud scanner arguments for the given source folders (comma separated): the folders, the compiled classes
# a Java folder needs, and every coverage report the test jobs left (JaCoCo, coverage.py, lcov).
# Writes args= to $GITHUB_OUTPUT, or to stdout when run by hand.
set -euo pipefail

IFS=, read -r -a dirs <<< "${1:-}"
src=() bin=()
for d in "${dirs[@]}"; do
  [ -d "$d" ] || continue
  if [[ "$d" == */src/main/java ]]; then
    classes="${d%/src/main/java}/target/classes"
    # without its classes the Java analyser fails the whole scan, so a module that did not build is left out
    if [ ! -d "$classes" ]; then echo "no classes for $d, not analysed" >&2; continue; fi
    bin+=("$classes")
  fi
  src+=("$d")
done

join() { local IFS=,; echo "$*"; }
list() { find . \( -name node_modules -o -name .git \) -prune -o -path "$1" -print 2>/dev/null | sed 's#^\./##' | paste -sd, -; }

args="-Dsonar.sources=$(join "${src[@]}")"
args+=" -Dsonar.exclusions=**/node_modules/**,**/__pycache__/**"
args+=" -Dsonar.python.version=3.11,3.12"
[ ${#bin[@]} -gt 0 ] && args+=" -Dsonar.java.binaries=$(join "${bin[@]}")"
jacoco=$(list "*/target/site/jacoco/jacoco.xml")
python=$(list "*/coverage.xml")
lcov=$(list "*/lcov.info")
[ -n "$jacoco" ] && args+=" -Dsonar.coverage.jacoco.xmlReportPaths=$jacoco"
[ -n "$python" ] && args+=" -Dsonar.python.coverage.reportPaths=$python"
[ -n "$lcov" ] && args+=" -Dsonar.javascript.lcov.reportPaths=$lcov"

echo "args=$args" >> "${GITHUB_OUTPUT:-/dev/stdout}"
