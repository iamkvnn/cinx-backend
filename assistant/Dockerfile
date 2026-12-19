# Build from the repository root: docker build -f assistant/Dockerfile .
FROM python:3.12-slim

WORKDIR /app
ENV PYTHONUNBUFFERED=1 PYDANTIC_AI_NO_BANNER=1

# the shared CINX libraries sit beside /app, where requirements.txt names them
COPY libs/python /libs/python
COPY assistant/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY assistant/ .
# icon packs, layout metrics and guide of the lesson styles; app/lesson_drafts/contract.py looks for them here
COPY contracts/lesson-style /contracts/lesson-style

EXPOSE 8092

# Run `alembic upgrade head` before starting a new version; the service never changes its own schema.
ENV TZ=UTC
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8092"]
