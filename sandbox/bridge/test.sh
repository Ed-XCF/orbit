#!/bin/sh
# Exercise the pinned host's real ACP transport and agent loop without touching its checkout.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
host=$(cd "${DSH_AGENT_DIR:-"$here/../../../dsh-agent"}" && pwd)
root=$(mktemp -d)
trap 'rm -rf "$root"' EXIT
cd "$root"
cp -R "$host/src" "$host/package.json" "$host/tsconfig.json" .
ln -s "$host/node_modules" .
mkdir tests
sed -e '/export interface HarnessOptions {/a\
  wrap?: (stream: Stream) => Stream
' -e 's/stream: agentStream/stream: options.wrap?.(agentStream) ?? agentStream/' -e 's/{ root: options.sessionsRoot }/{ root: options.sessionsRoot, compression: "none" }/' "$host/tests/harness.ts" > tests/harness.ts
cp "$here/tests/acp.fixture.ts" tests/acp.test.ts
cp "$here/tests/lifecycle.ts" src/
export ALWITH_DSH_WORKSPACE_ROOT="$(pwd -P)"
bun "$here/install.ts"
mkdir preset
echo '{"schemaVersion":1,"name":"test","extends":"minimal","plugins":[]}' > preset/alwith-dsh-preset.json
sed "s|/opt/orbit/presets/orbit|$ALWITH_DSH_WORKSPACE_ROOT/preset|" src/main.ts > src/test-main.ts
bun test tests/acp.test.ts
# DSH JSONL format.ts uses parameter properties.
bun check --no-script --erasableSyntaxOnly false
