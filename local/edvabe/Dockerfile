ARG DSH_IMAGE=dsh-agent-http:parallel-test
FROM ${DSH_IMAGE}
RUN useradd -m user && test -x /usr/bin/envd && test -f /app/src/main.ts
COPY port.ts /app/orbit-port.ts
CMD ["/usr/bin/envd"]
