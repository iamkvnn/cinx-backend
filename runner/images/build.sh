#!/usr/bin/env bash
# Builds the sandbox images under the names contracts/labs/cinx-lab-runtimes.yaml and cinx-lab-stacks.yaml give them.
# Also the ENVIRONMENT lab machines (cinx-lab-env-<id>:1, from contracts/labs/cinx-lab-environments.yaml) and the egress proxy (cinx-lab-proxy:1).
# Usage: images/build.sh [image-dir ...]   (default: all)
#        images/build.sh env      only the five lab machines and the proxy (env-ubuntu-* and lab-proxy)
set -euo pipefail
cd "$(dirname "$0")"

build() {
  local dir="$1" tag="$2"
  if [ -n "$ONLY" ] && ! grep -qw -- "$dir" <<<"$ONLY"; then return 0; fi
  echo "==> $tag (from $dir)"
  docker build -t "$tag" "$dir"
}

# The Java images are warmed by a real `mvn test` of the catalog's template, written into ./template for the build.
build_java() {
  local dir="$1" tag="$2" stack="$3"
  if [ -n "$ONLY" ] && ! grep -qw -- "$dir" <<<"$ONLY"; then return 0; fi
  rm -rf "$dir/template" && node template.mjs "$stack" "$dir/template"
  build "$dir" "$tag"
  rm -rf "$dir/template"
}

ONLY="$*"
[ "$ONLY" = "env" ] && ONLY="env-ubuntu-base env-ubuntu-node env-ubuntu-python env-ubuntu-java env-ubuntu-postgres lab-proxy"
build python-3.12 cinx-runner/python:3.12
build node-22 cinx-runner/node:22
build java-21 cinx-runner/java:21
build cpp-gcc14 cinx-runner/gcc:14
build postgres-16 cinx-runner/postgres:16

build stack-web-static cinx-runner/stack-web-static:1
build stack-react-vite cinx-runner/stack-react-vite:1
build stack-node-api cinx-runner/stack-node-api:1
build stack-python cinx-runner/stack-python:1
build stack-python-fastapi cinx-runner/stack-python-fastapi:1
build_java stack-java-maven cinx-runner/stack-java-maven:1 java-maven
build_java stack-java-spring cinx-runner/stack-java-spring:1 java-spring-boot
build stack-sql-postgres cinx-runner/stack-sql-postgres:1

# ENVIRONMENT lab machines: the base first, the others are built on it.
build env-ubuntu-base cinx-lab-env-ubuntu-base:1
build env-ubuntu-node cinx-lab-env-ubuntu-node:1
build env-ubuntu-python cinx-lab-env-ubuntu-python:1
build env-ubuntu-java cinx-lab-env-ubuntu-java:1
build env-ubuntu-postgres cinx-lab-env-ubuntu-postgres:1

# The proxy's Squid config comes from the catalog's egress list, written into the build context.
build_proxy() {
  if [ -n "$ONLY" ] && ! grep -qw -- lab-proxy <<<"$ONLY"; then return 0; fi
  node squid-conf.mjs lab-proxy/squid.conf.template
  build lab-proxy cinx-lab-proxy:1
  rm -f lab-proxy/squid.conf.template
}
build_proxy
