FROM python:3.12-slim
# extract_audio shells out to ffmpeg.
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
# the shared CINX libraries sit beside /app, where requirements.txt names them
COPY libs/python /libs/python
COPY subtitle-ai/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY subtitle-ai/app ./app
CMD ["uvicorn","app.main:app","--host","0.0.0.0","--port","8093"]
