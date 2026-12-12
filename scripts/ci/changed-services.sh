#!/usr/bin/env bash
# Which modules a change touches, for the CI/CD pipeline: Maven modules to build, Python and Node services to test,
# folders to analyse, service images to push, and which machine needs a rollout: the VPS (names=, deploy=) or the GCP
# worker (worker=, worker_deploy=). Usage: changed-services.sh <base commit>; no or unknown base means all.
# Writes modules=, python= and node= (JSON matrices), sonar=, services= (JSON matrix of images), names=, deploy=,
# worker= and worker_deploy= to $GITHUB_OUTPUT, or to stdout when run by hand.
set -euo pipefail

SERVICES="eureka gateway auth user commerce learning notification reporting recommendation campus assistant"
# built by Maven; the others build their image from source
MAVEN="eureka gateway auth user commerce learning notification reporting"
# on the GCP worker machine (docker-compose.worker.yml); vieneu is built there from upstream, not here
WORKER="render runner"
# tested in CI; subtitle-ai is not deployed yet
PYTHON="assistant recommendation subtitle-ai"
NODE="campus runner render"
# shared Maven modules: analysed when they change, built through -am by the services that use them
SHARED="common common-security"
base="${1:-}"
all=false
files=""
if [ -z "$base" ] || [ "$base" = "0000000000000000000000000000000000000000" ] \
  || ! git cat-file -e "$base^{commit}" 2>/dev/null; then
  all=true
else
  files=$(git diff --name-only "$base" HEAD)
fi

declare -A hit=() test=() own=() lib=() work=()
deploy=false
worker_deploy=false
for f in $files; do
  case "$f" in libs/*/*/*) lib[$(echo "$f" | cut -d/ -f1-3)]=1 ;; esac
  case "$f" in
    pom.xml|.github/workflows/ci.yml|.github/workflows/deploy.yml|scripts/ci/*) all=true ;;
    # common-security is used by gateway and by common; common by the domain services
    common-security/*) own[common-security]=1; for s in gateway auth user commerce learning notification reporting; do hit[$s]=1; done ;;
    common/*) own[common]=1; for s in auth user commerce learning notification reporting; do hit[$s]=1; done ;;
    libs/node/*) hit[campus]=1; work[runner]=1 ;;
    libs/python/cinx_llm/*) test[subtitle-ai]=1 ;;
    libs/python/*) hit[assistant]=1; hit[recommendation]=1 ;;
    contracts/lesson-style/*) hit[assistant]=1; work[render]=1 ;;
    contracts/labs/*|contracts/asyncapi/*) work[runner]=1 ;;
    eureka/*|gateway/*|auth/*|user/*|commerce/*|learning/*|notification/*|reporting/*|recommendation/*|campus/*|assistant/*) hit[${f%%/*}]=1; own[${f%%/*}]=1 ;;
    subtitle-ai/*) test[subtitle-ai]=1; own[subtitle-ai]=1 ;;
    runner/*|render/*) work[${f%%/*}]=1; own[${f%%/*}]=1 ;;
    docker-compose.worker.yml|livekit/*) worker_deploy=true ;;
    docker-compose.prod.yml|mysql-init/*) deploy=true ;;
  esac
done
if $all; then
  for s in $SERVICES $PYTHON $NODE $SHARED; do hit[$s]=1; test[$s]=1; own[$s]=1; done
  for s in $PYTHON $NODE; do [[ " $SERVICES " == *" $s "* ]] || unset "hit[$s]"; done
  for s in $WORKER; do work[$s]=1; done
  for l in libs/*/*/; do lib[${l%/}]=1; done
  deploy=true
  worker_deploy=true
fi
for s in "${!hit[@]}" "${!work[@]}"; do test[$s]=1; done

workers=()
for s in $WORKER; do [ -n "${work[$s]:-}" ] && workers+=("$s"); done
[ ${#workers[@]} -gt 0 ] && worker_deploy=true

list=()
for s in $SERVICES; do [ -n "${hit[$s]:-}" ] && list+=("$s"); done
[ ${#list[@]} -gt 0 ] && deploy=true

mvn=()
for s in "${list[@]}"; do [[ " $MAVEN " == *" $s "* ]] && mvn+=("$s"); done
modules=$(IFS=,; echo "${mvn[*]}")
matrix="["
for s in "${list[@]}" "${workers[@]}"; do
  # these copy files from the repository root, the rest build from their own folder
  case "$s" in commerce|learning|reporting|recommendation|campus|assistant|render|runner) ctx="." ;; *) ctx="./$s" ;; esac
  java=false; [[ " $MAVEN " == *" $s "* ]] && java=true
  matrix+="{\"service\":\"$s\",\"context\":\"$ctx\",\"file\":\"./$s/Dockerfile\",\"java\":$java},"
done
matrix="${matrix%,}]"

python="["
for s in $PYTHON; do
  [ -n "${test[$s]:-}" ] || continue
  case "$s" in
    assistant) v=3.12; req=requirements-dev.txt; compile="app evals alembic" ;;
    recommendation) v=3.11; req=requirements.txt; compile="app evals" ;;
    *) v=3.12; req=requirements.txt; compile="app evals" ;;
  esac
  python+="{\"service\":\"$s\",\"python\":\"$v\",\"requirements\":\"$req\",\"compile\":\"$compile\"},"
done
python="${python%,}]"
node="["
for s in $NODE; do [ -n "${test[$s]:-}" ] && node+="{\"service\":\"$s\"},"; done
node="${node%,}]"

# the folders of code the change touched, for the pull request analysis
src=()
for s in $SHARED $MAVEN; do [ -n "${own[$s]:-}" ] && src+=("$s/src/main/java"); done
for s in $PYTHON; do [ -n "${own[$s]:-}" ] && src+=("$s/app"); done
for s in $NODE; do [ -n "${own[$s]:-}" ] && src+=("$s/src"); done
for l in "${!lib[@]}"; do src+=("$l"); done
sonar=$(IFS=,; echo "${src[*]}")

out="${GITHUB_OUTPUT:-/dev/stdout}"
{
  echo "modules=$modules"
  echo "python=$python"
  echo "node=$node"
  echo "sonar=$sonar"
  echo "services=$matrix"
  echo "names=${list[*]}"
  echo "deploy=$deploy"
  echo "worker=${workers[*]}"
  echo "worker_deploy=$worker_deploy"
} >> "$out"
