#!/usr/bin/env bash
# Run the local controller alone, or run the isolated Orbit check and stop it.
set -euo pipefail
cd "$(dirname "$0")/../.."
mode=${1:-serve}
case "$mode" in
  serve) ;;
  preview)
    : "${ORBIT_CLAUDE_SETTINGS:?Set the path to your Claude Code DeepSeek settings}"
    ;;
  check)
    export ORBIT_DATABASE_URL="${ORBIT_DATABASE_URL:-jdbc:postgresql://127.0.0.1:5432/postgres}"
    export ORBIT_DATABASE_USERNAME="${ORBIT_DATABASE_USERNAME:-$(id -un)}"
    export ORBIT_DATABASE_PASSWORD="${ORBIT_DATABASE_PASSWORD:-}"
    test -f backend/target/orbit-0.0.1-SNAPSHOT.jar || backend/mvnw -f backend/pom.xml package -DskipTests
    ;;
  *) echo "Usage: $0 [serve|check|preview]" >&2; exit 2 ;;
esac

image=${DSH_IMAGE:-orbit-dsh-agent:304c7a0}
platform=$(docker image inspect --format '{{.Os}}/{{.Architecture}}' "$image")
docker build --platform "$platform" --build-arg "DSH_IMAGE=$image" -t orbit-dsh:local local/edvabe
work=$(mktemp -d)
cleanup() {
  if [[ -n "${controller:-}" ]]; then
    kill "$controller" 2>/dev/null || true
    wait "$controller" 2>/dev/null || true
  fi
  rm -rf "$work"
}
trap cleanup EXIT
version=v0.4.5
(
  cd "$work"
  go mod download github.com/contember/edvabe@$version
  cp -R "$(go env GOMODCACHE)/github.com/contember/edvabe@$version/." .
  chmod -R u+w .
  # v0.4.5 has no bind-address or custom base-image flag. Keep the original
  # module cache intact and use a separate label for restart discovery.
  sed -i.bak 's/fmt.Sprintf(":%d", \*port)/fmt.Sprintf("127.0.0.1:%d", *port)/' cmd/edvabe/main.go
  grep -Fq 'fmt.Sprintf("127.0.0.1:%d", *port)' cmd/edvabe/main.go
  sed -i.bak 's|edvabe/base:latest|orbit-dsh:local|g' internal/sandbox/manager.go
  sed -i.bak 's|edvabe/envd-source:latest|orbit-dsh:local|g' internal/agent/upstream/envd_source.go
  sed -i.bak 's/"edvabe.managed"/"orbit.edvabe.managed"/' internal/runtime/docker/runtime.go
  go build -o ./orbit-edvabe ./cmd/edvabe
)
export EDVABE_REUSE_IMAGES=1 EDVABE_SECURITY_OPT=no-new-privileges EDVABE_STATE_DIR="$work/state"
export DOCKER_HOST="$(docker context inspect --format '{{.Endpoints.docker.Host}}')"
export EDVABE_DOCKER_NETWORK=orbit-edvabe
unset EDVABE_EXTRA_BINDS EDVABE_BUILD_CODE_INTERPRETER
docker network inspect orbit-edvabe >/dev/null 2>&1 || docker network create --internal orbit-edvabe
test "$(docker network inspect --format '{{.Internal}}' orbit-edvabe)" = true
"$work/orbit-edvabe" serve --port 18984 &
controller=$!
if [[ "$mode" != serve ]]; then
  for i in {1..100}; do
    kill -0 "$controller"
    if curl -fsS -H "X-API-Key: edvabe_local" -o /dev/null http://127.0.0.1:18984/health 2>/dev/null; then
      if [[ "$mode" == preview ]]; then
        shift
        uv run --no-project --with e2b==2.68.1 --with boto3==1.45.8 --with botocore==1.45.8 python local/preview.py "$@"
        exit 0
      fi
      uv run --no-project --with e2b==2.68.1 --with boto3==1.45.8 --with botocore==1.45.8 python local/check.py --only edvabe
      exit 0
    fi
    sleep 0.1
  done
  echo "Edvabe did not start on port 18984" >&2
  exit 1
fi
wait "$controller"
