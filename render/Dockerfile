# Build from the cinx repository root:
#   docker build -f render/Dockerfile -t cinx-render-service .
# Chrome Headless Shell (about 140 MB), the Piper binary and the Piper voice files are downloaded while the image is built
# (pinned, checksummed); the worker needs no Docker socket.
FROM node:24-bookworm-slim AS build
WORKDIR /app
RUN corepack enable
COPY render/package.json render/pnpm-lock.yaml render/pnpm-workspace.yaml ./
RUN pnpm install --frozen-lockfile
COPY render/tsconfig.json ./
COPY render/src ./src
RUN pnpm build && pnpm prune --prod

# Piper (GPL-3.0) is only ever run as a separate process. Voice licences are listed in the README.
FROM node:24-bookworm-slim AS piper
ARG TARGETARCH
ARG PIPER_VERSION=2023.11.14-2
ARG PIPER_SHA256_X86_64=a50cb45f355b7af1f6d758c1b360717877ba0a398cc8cbe6d2a7a3a26e225992
ARG PIPER_SHA256_AARCH64=fea0fd2d87c54dbc7078d0f878289f404bd4d6eea6e7444a77835d1537ab88eb
ARG VOICES_REV=v1.0.0
ARG VAIS1000_ONNX_SHA256=ec7c89e2c85f4d1edc24b6120c18aaf1bda614f06b511567eb9c7c0de15e2dab
ARG VAIS1000_JSON_SHA256=fafb9da1354ed4b77c31af228ed41fb41cd825c14cffa105454b25e6ae751ee0
RUN apt-get update && apt-get install -y --no-install-recommends curl ca-certificates && rm -rf /var/lib/apt/lists/*
RUN set -eux; \
    case "${TARGETARCH:-amd64}" in \
      amd64) arch=x86_64; sha="$PIPER_SHA256_X86_64" ;; \
      arm64) arch=aarch64; sha="$PIPER_SHA256_AARCH64" ;; \
      *) echo "no Piper build for ${TARGETARCH}" >&2; exit 1 ;; \
    esac; \
    curl -fsSL -o /tmp/piper.tgz "https://github.com/rhasspy/piper/releases/download/${PIPER_VERSION}/piper_linux_${arch}.tar.gz"; \
    echo "${sha}  /tmp/piper.tgz" | sha256sum -c -; \
    mkdir -p /opt/piper/voices; \
    tar -xzf /tmp/piper.tgz -C /opt/piper --strip-components=1; \
    rm /tmp/piper.tgz
# vi_VN vais1000 (medium, 22.05 kHz): CC BY 4.0, https://huggingface.co/rhasspy/piper-voices/tree/v1.0.0/vi/vi_VN/vais1000/medium
RUN set -eux; \
    base="https://huggingface.co/rhasspy/piper-voices/resolve/${VOICES_REV}/vi/vi_VN/vais1000/medium"; \
    curl -fsSL -o /opt/piper/voices/vi_VN-vais1000-medium.onnx "${base}/vi_VN-vais1000-medium.onnx"; \
    curl -fsSL -o /opt/piper/voices/vi_VN-vais1000-medium.onnx.json "${base}/vi_VN-vais1000-medium.onnx.json"; \
    echo "${VAIS1000_ONNX_SHA256}  /opt/piper/voices/vi_VN-vais1000-medium.onnx" | sha256sum -c -; \
    echo "${VAIS1000_JSON_SHA256}  /opt/piper/voices/vi_VN-vais1000-medium.onnx.json" | sha256sum -c -

FROM node:24-bookworm-slim
WORKDIR /app
ENV NODE_ENV=production
# the shared libraries Chrome Headless Shell links against, and fonts that cover Vietnamese and code
RUN apt-get update && apt-get install -y --no-install-recommends \
      libnss3 libdbus-1-3 libatk1.0-0 libatk-bridge2.0-0 libgbm1 libasound2 libxrandr2 libxkbcommon0 \
      libxfixes3 libxcomposite1 libxdamage1 libpango-1.0-0 libcairo2 libcups2 \
      fonts-noto-core fonts-noto-mono fonts-liberation ffmpeg \
    && rm -rf /var/lib/apt/lists/*
COPY --from=piper /opt/piper /opt/piper
ENV PIPER_BINARY=/opt/piper/piper PIPER_VOICES_DIR=/opt/piper/voices
COPY --from=build /app/node_modules ./node_modules
COPY --from=build /app/dist ./dist
COPY render/package.json ./
# layout-metrics.json, components.json and the icon packs a layout set's PPTX is drawn from (src/style/layout-data.ts)
COPY contracts/lesson-style/layout-metrics.json contracts/lesson-style/components.json ./contracts/lesson-style/
COPY contracts/lesson-style/icons/*.json ./contracts/lesson-style/icons/
ENV RENDER_LESSON_STYLE_DIR=/app/contracts/lesson-style
# the browser lands in /app/node_modules/.remotion, where the worker finds it at run time
RUN node dist/browser-install.js && chmod -R a+rX /app/node_modules/.remotion
# a container has no privileges for Chrome's own sandbox
ENV RENDER_CHROME_NO_SANDBOX=true
USER node
EXPOSE 8095
ENV TZ=UTC
CMD ["node", "--enable-source-maps", "dist/index.js"]
