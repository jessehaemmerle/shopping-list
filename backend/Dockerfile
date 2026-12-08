# Production image for the Einkauf backend (Next.js standalone).
# Build:  docker build -t einkauf-backend backend
# Run:    docker run --env-file backend/.env.production -p 127.0.0.1:3000:3000 einkauf-backend
# Migrations run on start (set RUN_MIGRATIONS=false to skip).

FROM node:22-alpine AS deps
WORKDIR /app
RUN corepack enable
COPY package.json pnpm-lock.yaml ./
RUN pnpm install --frozen-lockfile

FROM node:22-alpine AS build
WORKDIR /app
RUN corepack enable
ENV NEXT_TELEMETRY_DISABLED=1
COPY --from=deps /app/node_modules ./node_modules
COPY . .
RUN pnpm build

FROM node:22-alpine AS migrate-deps
WORKDIR /migrate
RUN npm init -y >/dev/null && npm install --omit=dev --no-audit --no-fund drizzle-orm@0.45.4 postgres@4.2.0

FROM node:22-alpine AS runner
WORKDIR /app
ENV NODE_ENV=production NEXT_TELEMETRY_DISABLED=1 PORT=3000 HOSTNAME=0.0.0.0
RUN addgroup -S app && adduser -S app -G app
# Code is owned by root and read-only for the app user; only the Next.js cache is writable.
COPY --from=build /app/.next/standalone ./
COPY --from=build /app/.next/static ./.next/static
COPY --from=build /app/drizzle ./drizzle
COPY --from=migrate-deps /migrate/node_modules ./migrate/node_modules
COPY docker/migrate.mjs docker/entrypoint.sh ./migrate/
RUN mkdir -p .next/cache && chown app:app .next/cache
USER app
EXPOSE 3000
HEALTHCHECK --interval=30s --timeout=5s CMD wget -qO- http://127.0.0.1:3000/v1/health || exit 1
ENTRYPOINT ["sh", "/app/migrate/entrypoint.sh"]
