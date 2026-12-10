# Sandbox image for stack python-pytest: Python 3.12 and pytest. No bytecode is written (the runner sets the variable).
FROM python:3.12-slim
RUN pip install --no-cache-dir pytest==8.4.2 \
    && useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin runner
WORKDIR /work
USER runner
