# Sandbox image for stack python-fastapi: FastAPI, Pydantic, httpx (the TestClient's transport) and pytest.
FROM python:3.12-slim
RUN pip install --no-cache-dir pytest==8.4.2 fastapi==0.116.2 pydantic==2.11.10 httpx==0.28.1 \
    && useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin runner
WORKDIR /work
USER runner
