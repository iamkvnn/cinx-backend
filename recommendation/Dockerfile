# Build from the repository root: docker build -f recommendation/Dockerfile .
FROM python:3.11-slim

WORKDIR /app

# the shared CINX libraries sit beside /app, where requirements.txt names them
COPY libs/python /libs/python
COPY recommendation/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY recommendation/ .

RUN mkdir -p /app/models_store

EXPOSE 8090

ENV TZ=UTC
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8090"]
