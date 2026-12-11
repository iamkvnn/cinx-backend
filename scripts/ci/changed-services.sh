#!/usr/bin/env bash
# Which core modules a change touches, for the CI/CD pipeline: Maven modules to build, service images to push,
# and whether production needs a rollout. Usage: changed-services.sh <base commit>; no or unknown base means all.
# Writes modules=, services= (JSON matrix) and deploy= to $GITHUB_OUTPUT, or to stdout when run by hand.
set -euo pipefail

SERVICES="eureka gateway auth user commerce learning notification reporting recommendation campus assistant"
# built by Maven; the others build their image from source
MAVEN="eureka gateway auth user commerce learning notification reporting"
base="${1:-}"
all=false
files=""
if [ -z "$base" ] || [ "$base" = "0000000000000000000000000000000000000000" ] \
  || ! git cat-file -e "$base^{commit}" 2>/dev/null; then
  all=true
else
  files=$(git diff --name-only "$base" HEAD)
fi

declare -A hit=()
deploy=false
for f in $files; do
  case "$f" in
    pom.xml|.github/workflows/ci.yml|.github/workflows/deploy.yml|scripts/ci/*) all=true ;;
    # common-security is used by gateway and by common; common by the domain services
    common-security/*) for s in gateway auth user commerce learning notification reporting; do hit[$s]=1; done ;;
    common/*) for s in auth user commerce learning notification reporting; do hit[$s]=1; done ;;
    libs/node/*) hit[campus]=1 ;;
    libs/python/*) hit[assistant]=1; hit[recommendation]=1 ;;
    contracts/lesson-style/*) hit[assistant]=1 ;;
    eureka/*|gateway/*|auth/*|user/*|commerce/*|learning/*|notification/*|reporting/*|recommendation/*|campus/*|assistant/*) hit[${f%%/*}]=1 ;;
    docker-compose.prod.yml|mysql-init/*|livekit/*) deploy=true ;;
  esac
done
if $all; then for s in $SERVICES; do hit[$s]=1; done; deploy=true; fi

list=()
for s in $SERVICES; do [ -n "${hit[$s]:-}" ] && list+=("$s"); done
[ ${#list[@]} -gt 0 ] && deploy=true

mvn=()
for s in "${list[@]}"; do [[ " $MAVEN " == *" $s "* ]] && mvn+=("$s"); done
modules=$(IFS=,; echo "${mvn[*]}")
matrix="["
for s in "${list[@]}"; do
  # these copy files from the repository root, the rest build from their own folder
  case "$s" in commerce|learning|reporting|recommendation|campus|assistant) ctx="." ;; *) ctx="./$s" ;; esac
  java=false; [[ " $MAVEN " == *" $s "* ]] && java=true
  matrix+="{\"service\":\"$s\",\"context\":\"$ctx\",\"file\":\"./$s/Dockerfile\",\"java\":$java},"
done
matrix="${matrix%,}]"

out="${GITHUB_OUTPUT:-/dev/stdout}"
{
  echo "modules=$modules"
  echo "services=$matrix"
  echo "names=${list[*]}"
  echo "deploy=$deploy"
} >> "$out"
