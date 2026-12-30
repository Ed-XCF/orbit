ARG DSH_IMAGE=orbit-dsh-agent:304c7a0
FROM ${DSH_IMAGE}
WORKDIR /app
USER root
RUN command -v git || (apt-get update && apt-get install -y --no-install-recommends git ca-certificates && rm -rf /var/lib/apt/lists/*)
COPY sandbox/bridge/install.ts sandbox/bridge/dsh.patch /opt/orbit/bridge/
RUN bun /opt/orbit/bridge/install.ts && \
    echo 'export { lifecycle } from "/opt/orbit/plugins/shared/context.ts"' > src/lifecycle.ts && \
    mkdir -p /workspace && chown bun:bun /workspace
COPY sandbox/presets /opt/orbit/presets/
COPY plugins/shared /opt/orbit/plugins/shared/
COPY plugins/guardrails/src /opt/orbit/plugins/guardrails/src/
COPY plugins/audit/src /opt/orbit/plugins/audit/src/
COPY plugins/mcp/src /opt/orbit/plugins/mcp/src/
RUN chmod -R a-w /opt/orbit /app/src
ENV ALWITH_DSH_PRESET=/opt/orbit/presets/orbit ALWITH_DSH_WORKSPACE_ROOT=/workspace HOME=/home/bun
USER bun
ENTRYPOINT ["bun","src/main.ts"]
CMD []
