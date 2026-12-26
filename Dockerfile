# Production-ready multi-stage Dockerfile for ANKITA Student AI Assistant (Cloud Run)
# Uses Node.js 22 (built-in TypeScript type-stripping supports `node server.ts`).

FROM node:22-slim AS builder
WORKDIR /app

# Install full dependencies (project uses bun.lock without package-lock.json; npm install preserves compatibility)
COPY package.json ./
RUN npm install --no-audit --no-fund

# Copy frontend and server sources needed for Vite production build
COPY index.html vite.config.ts tsconfig.json favicon.ico metadata.json ./
COPY public ./public
COPY src ./src
COPY server.ts ./server.ts

# Build frontend into /app/dist
RUN npm run build

# ---- Runtime stage ----
FROM node:22-slim AS runner
WORKDIR /app

ENV NODE_ENV=production
ENV PORT=3000

# Install production runtime dependencies only (server.ts imports dotenv, express, @google/genai, ws)
COPY package.json ./
RUN npm install --omit=dev --no-audit --no-fund && npm cache clean --force

# Copy built static frontend and server TypeScript entrypoints (never copy .env* or .ankita-secrets/)
COPY --from=builder /app/dist ./dist
COPY server.ts ./server.ts
COPY src/server ./src/server
COPY src/lib/voiceCommands.ts ./src/lib/voiceCommands.ts

# Run as built-in non-root user
RUN chown -R node:node /app
USER node

EXPOSE 3000

# Cloud Run uses its own HTTP startup/liveness probes, but HEALTHCHECK aids local Docker verification
HEALTHCHECK --interval=30s --timeout=5s --start-period=15s --retries=3 \
  CMD node -e "fetch('http://127.0.0.1:' + (process.env.PORT || 3000) + '/api/health').then(r => process.exit(r.ok ? 0 : 1)).catch(() => process.exit(1))"

CMD ["node", "server.ts"]
