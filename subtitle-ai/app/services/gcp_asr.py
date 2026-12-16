import logging
import uuid
from collections.abc import Callable
from pathlib import Path
from typing import Any

from app.core.config import settings
from app.models import ASRSegment, WordTimestamp


logger = logging.getLogger(__name__)

# Job languages are ISO 639-1; Speech-to-Text wants a region tag.
LANGUAGE_TAGS = {"vi": "vi-VN", "en": "en-US", "ja": "ja-JP", "ko": "ko-KR", "fr": "fr-FR", "de": "de-DE", "es": "es-ES",
                 "pt": "pt-BR", "zh": "cmn-Hans-CN", "th": "th-TH", "id": "id-ID"}


def language_tag(language: str | None) -> str:
    """The tag sent to Google: the mapped one, the code itself when it already has a region, or auto detection."""
    code = (language or "").strip()
    if not code:
        return "auto"
    return LANGUAGE_TAGS.get(code.lower(), code)


def _seconds(offset: Any) -> float:
    """A protobuf duration as the client returns it (timedelta, or an object with total_seconds / seconds and nanos)."""
    if offset is None:
        return 0.0
    if hasattr(offset, "total_seconds"):
        return float(offset.total_seconds())
    return float(getattr(offset, "seconds", 0) or 0) + float(getattr(offset, "nanos", 0) or 0) / 1e9


def _words(alternative: Any) -> list[WordTimestamp]:
    words: list[WordTimestamp] = []
    for w in getattr(alternative, "words", None) or []:
        text = (w.word or "").strip()
        if text:
            confidence = float(w.confidence) if getattr(w, "confidence", 0.0) else None
            words.append(WordTimestamp(word=text, start=_seconds(w.start_offset), end=_seconds(w.end_offset),
                                       probability=confidence))
    return words


def _segment(result: Any, index: int, previous_end: float) -> ASRSegment | None:
    """The segment of one result, or None when it holds no text."""
    alternatives = getattr(result, "alternatives", None) or []
    if not alternatives:
        return None
    best = alternatives[0]
    text = (getattr(best, "transcript", "") or "").strip()
    if not text:
        return None
    words = _words(best)
    end = words[-1].end if words else _seconds(getattr(result, "result_end_offset", None))
    start = words[0].start if words else min(previous_end, end)
    return ASRSegment(id=index, start=start, end=max(end, start), text=text, words=words)


def parse_results(results: list[Any]) -> dict:
    """Google's results as the processor's ASR result: one segment per result, its words timed, the language from the
    results. Word confidence is left out when Google gave none (Chirp 3 does not), so the quality report skips it."""
    segments: list[ASRSegment] = []
    languages: list[str] = []
    for result in results:
        segment = _segment(result, len(segments), segments[-1].end if segments else 0.0)
        if segment is None:
            continue
        segments.append(segment)
        code = (getattr(result, "language_code", "") or "").strip()
        if code:
            languages.append(code.split("-")[0].lower())
    language = max(set(languages), key=languages.count) if languages else "und"
    return {
        "language": language,
        # Google reports no detection score
        "language_probability": None,
        "duration": segments[-1].end if segments else 0.0,
        "segments": segments,
    }


def transcribe_with_gcp(
    audio_path: Path,
    language: str | None = None,
    on_progress: Callable[[float], None] | None = None,
) -> dict:
    """Upload the audio to the temporary bucket, batch-recognise it, delete the object."""
    if not settings.GCP_PROJECT_ID or not settings.GCP_STT_BUCKET:
        raise RuntimeError("GCP_PROJECT_ID and GCP_STT_BUCKET must be set when ASR_ENGINE is gcp")
    from google.api_core.client_options import ClientOptions
    from google.cloud import storage
    from google.cloud.speech_v2 import SpeechClient
    from google.cloud.speech_v2.types import cloud_speech

    tag = language_tag(language or settings.SOURCE_LANGUAGE_HINT)
    blob = storage.Client(project=settings.GCP_PROJECT_ID).bucket(settings.GCP_STT_BUCKET).blob(
        f"subtitle-ai/{uuid.uuid4()}{audio_path.suffix}"
    )
    uri = f"gs://{blob.bucket.name}/{blob.name}"
    logger.info("Starting ASR audio=%s engine=gcp model=%s location=%s language=%s", audio_path,
                settings.GCP_STT_MODEL, settings.GCP_STT_LOCATION, tag)
    try:
        blob.upload_from_filename(str(audio_path))
        if on_progress:
            on_progress(0.1)
        client = SpeechClient(
            client_options=ClientOptions(api_endpoint=f"{settings.GCP_STT_LOCATION}-speech.googleapis.com")
            if settings.GCP_STT_LOCATION != "global" else None
        )
        request = cloud_speech.BatchRecognizeRequest(
            recognizer=f"projects/{settings.GCP_PROJECT_ID}/locations/{settings.GCP_STT_LOCATION}/recognizers/_",
            config=cloud_speech.RecognitionConfig(
                auto_decoding_config=cloud_speech.AutoDetectDecodingConfig(),
                language_codes=[tag],
                model=settings.GCP_STT_MODEL,
                features=cloud_speech.RecognitionFeatures(enable_word_time_offsets=True,
                                                         enable_automatic_punctuation=True),
            ),
            files=[cloud_speech.BatchRecognizeFileMetadata(uri=uri)],
            recognition_output_config=cloud_speech.RecognitionOutputConfig(
                inline_response_config=cloud_speech.InlineOutputConfig()
            ),
        )
        response = client.batch_recognize(request=request).result(timeout=settings.GCP_STT_TIMEOUT_SECONDS)
        file_result = response.results[uri]
        if file_result.error and file_result.error.message:
            raise RuntimeError(f"Speech-to-Text failed: {file_result.error.message}")
        transcript = file_result.transcript
        if not transcript.results and file_result.inline_result.transcript.results:
            transcript = file_result.inline_result.transcript
        parsed = parse_results(list(transcript.results))
    finally:
        try:
            blob.delete()
        except Exception:
            logger.warning("Could not delete the temporary audio object uri=%s", uri, exc_info=True)
    if on_progress:
        on_progress(1.0)
    logger.info("ASR completed audio=%s language=%s segments=%s", audio_path, parsed["language"], len(parsed["segments"]))
    return parsed
