# Sandbox image for node-22-js and node-22-ts: Node 22, the TypeScript compiler the catalog's compile command calls, and
# @types/node under /node_modules so tsc finds `require` and `process` from any /work/solution.ts.
FROM node:22-slim
RUN npm install -g typescript@5.9.3 \
    && (mkdir /tmp/types && cd /tmp/types && npm init -y >/dev/null && npm install --ignore-scripts @types/node@22 && mv node_modules /node_modules && rm -rf /tmp/types) \
    && npm cache clean --force \
    && useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin runner
WORKDIR /work
USER runner
