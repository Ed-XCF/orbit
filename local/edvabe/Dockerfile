ARG DSH_IMAGE=orbit-dsh-agent:304c7a0
FROM ${DSH_IMAGE}
RUN useradd -m user && test -x /usr/bin/envd && test -f /app/src/main.ts
COPY port.ts /app/orbit-port.ts
COPY conversation.mjs /app/conversation.mjs
COPY provider.ts /app/orbit-provider.ts
CMD ["/usr/bin/envd"]
