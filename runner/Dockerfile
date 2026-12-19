# Build from the cinx repository root, so the runtime catalog in contracts/ is part of the context:
#   docker build -f runner/Dockerfile -t cinx-runner-service .
# The service needs the Docker socket (mounted by compose) and the runner images from runner/images/build.sh.
FROM node:24-alpine AS build
WORKDIR /app
RUN corepack enable
# the shared CINX packages sit beside /app, where package.json names them
COPY libs/node /libs/node
COPY runner/package.json runner/pnpm-lock.yaml runner/pnpm-workspace.yaml ./
RUN pnpm install --frozen-lockfile
COPY runner/tsconfig.json ./
COPY runner/src ./src
RUN pnpm build && pnpm prune --prod

FROM node:24-alpine
WORKDIR /app
ENV NODE_ENV=production
COPY --from=build /app/node_modules ./node_modules
COPY --from=build /app/dist ./dist
COPY runner/package.json ./
COPY contracts/labs/cinx-lab-runtimes.yaml ./contracts/cinx-lab-runtimes.yaml
COPY contracts/labs/cinx-lab-stacks.yaml ./contracts/cinx-lab-stacks.yaml
COPY contracts/labs/cinx-lab-environments.yaml ./contracts/cinx-lab-environments.yaml
USER node
EXPOSE 8094
ENV TZ=UTC
CMD ["node", "--enable-source-maps", "dist/index.js"]
