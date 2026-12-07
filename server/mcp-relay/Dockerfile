# SZ Files MCP relay. Build context: this directory (server/mcp-relay, or /opt/stacks/files-ai on meerkat).
# node:22-alpine pinned by digest (the digest meerkat's Friends host already runs); move it only on purpose.
ARG NODE_IMAGE=node:22-alpine@sha256:0a7108bf6c7bf5de370ffb1a3ed6be93d405b43ff159f681a8d18c0e2bc2e402

FROM ${NODE_IMAGE} AS deps
WORKDIR /app
COPY package.json package-lock.json ./
# Exactly the lockfile (ws only); no install scripts run.
RUN npm ci --omit=dev --ignore-scripts --no-audit --no-fund && npm cache clean --force

FROM ${NODE_IMAGE} AS runtime
WORKDIR /app
# uid 10001 like the server's other stacks; /data is the only writable path (the root filesystem is read-only).
RUN adduser -D -H -u 10001 relay && mkdir /data && chown 10001:10001 /data && chmod 700 /data
COPY --from=deps /app/node_modules ./node_modules
COPY package.json ./
COPY src ./src
ENV NODE_ENV=production RELAY_DATA_DIR=/data RELAY_HOST=0.0.0.0 RELAY_PORT=8080
USER 10001:10001
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --retries=3 CMD wget -q -O /dev/null http://127.0.0.1:8080/healthz || exit 1
CMD ["node", "--max-old-space-size=96", "src/main.js"]
