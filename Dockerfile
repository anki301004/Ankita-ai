# Reproducible multi-stage Dockerfile for ANKITA Student AI Assistant (Cloud Run)
# Keeps Bun 1.4.5 + bun.lock as the single source of truth for dependency resolution,
# and runs the server on Node.js 22 LTS (native TypeScript type-stripping for `node server.ts`).

# ---- Stage 1: Build frontend with frozen Bun lockfile ----
FROM oven/bun:1.4.5-slim AS builder
WORKDIR /app

COPY package.json bun.lock ./
RUN bun install --frozen-lockfile

COPY index.html vite.config.ts tsconfig.json favicon.ico metadata.json ./
COPY public ./public
COPY src ./src
COPY server.ts ./server.ts

RUN bun run build

# ---- Stage 2: Production-only dependencies with frozen Bun lockfile ----
FROM oven/bun:1.4.5-slim AS prod-deps
WORKDIR /app

COPY package.json bun.lock ./
RUN bun install --frozen-lockfile --production

# ---- Stage 3: Minimal non-root Node.js 22 runtime ----
FROM node:22-slim AS runner
WORKDIR /app

ENV NODE_ENV=production
ENV PORT=3000

COPY --from=prod-deps /app/node_modules ./node_modules
COPY package.json ./
COPY --from=builder /app/dist ./dist
COPY server.ts ./server.ts
COPY src/server ./src/server
COPY src/lib/voiceCommands.ts ./src/lib/voiceCommands.ts

# Run strictly as built-in non-root user; never bake .env* or .ankita-secrets/ into image layers
RUN chown -R node:node /app
USER node

EXPOSE 3000

HEALTHCHECK --interval=30s --timeout=5s --start-period=15s --retries=3 \
  CMD node -e "fetch('http://127.0.0.1:' + (process.env.PORT || 3000) + '/api/health').then(r => process.exit(r.ok ? 0 : 1)).catch(() => process.exit(1))"

CMD ["node", "server.ts"]
