ARG DSH_IMAGE=orbit-dsh-agent:304c7a0
FROM ${DSH_IMAGE}
RUN apt-get update && apt-get install -y --no-install-recommends git ca-certificates nftables && rm -rf /var/lib/apt/lists/*
RUN useradd -m user && test -x /usr/bin/envd && test -f /app/src/main.ts
COPY port.ts /app/orbit-port.ts
COPY conversation.mjs /app/conversation.mjs
COPY provider.ts /app/orbit-provider.ts
CMD ["/usr/bin/envd"]
