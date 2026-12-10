# ENVIRONMENT lab machine with Node 22 (the official node:22-slim build copied in) and pnpm; npm's global config carries the proxy.
FROM node:22-slim AS node

FROM cinx-lab-env-ubuntu-base:1
COPY --from=node /usr/local/ /usr/local/
# the base's proxy does not resolve at build time; npm reads the global config written after the installs
RUN npm install -g pnpm@11.18.0 \
    && npm cache clean --force \
    && mkdir -p /usr/local/etc && cp /etc/npmrc /usr/local/etc/npmrc
