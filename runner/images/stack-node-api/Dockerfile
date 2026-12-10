# Sandbox image for stack node-api: Express 5 and Fastify 5 APIs graded by Vitest and supertest. The libraries live in /opt/stack/node_modules, which the runner links into the work
# dir as a root-owned symlink; the grading container has no network and a read-only root, so nothing is installed later.
FROM node:22-slim
RUN useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin runner
WORKDIR /opt/stack
COPY package.json ./
RUN npm install --no-audit --no-fund --loglevel=error && npm cache clean --force && chmod -R a+rX /opt/stack
ENV PATH=/opt/stack/node_modules/.bin:$PATH
WORKDIR /work
USER runner
