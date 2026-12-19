# Build from the cinx repository root, so the shared packages in libs/ are part of the context:
#   docker build -f campus/Dockerfile -t cinx-campus .
FROM node:24-alpine AS build
WORKDIR /app
RUN corepack enable
# the shared CINX packages sit beside /app, where package.json names them
COPY libs/node /libs/node
COPY campus/package.json campus/pnpm-lock.yaml campus/pnpm-workspace.yaml ./
RUN pnpm install --frozen-lockfile
COPY campus/tsconfig.json ./
COPY campus/src ./src
RUN pnpm build && pnpm prune --prod

FROM node:24-alpine
WORKDIR /app
ENV NODE_ENV=production
COPY --from=build /app/node_modules ./node_modules
COPY --from=build /app/dist ./dist
COPY campus/drizzle ./drizzle
COPY campus/package.json ./
USER node
EXPOSE 2567
ENV TZ=UTC
CMD ["node", "--enable-source-maps", "dist/index.js"]
