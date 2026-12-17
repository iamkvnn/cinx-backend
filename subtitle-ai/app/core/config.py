from pydantic import AliasChoices, Field
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    APP_NAME: str = "subtitle-ai"
    APP_ENV: str = "dev"

    RABBITMQ_HOST: str = "localhost"
    RABBITMQ_PORT: int = 5672
    RABBITMQ_USER: str = Field(
        default="guest",
        validation_alias=AliasChoices("RABBITMQ_USERNAME", "RABBITMQ_USER"),
    )
    RABBITMQ_PASSWORD: str
    LEARNING_EXCHANGE: str = Field(
        default="learning.events.exchange",
        validation_alias=AliasChoices("LEARNING_EXCHANGE", "COURSE_EXCHANGE"),
    )
    AI_SUBTITLE_EXCHANGE: str = "ai.subtitle.events.exchange"
    # Generation requests; translations have their own queue so they never wait behind one.
    SUBTITLE_QUEUE: str = "subtitle-ai.learning.queue"
    SUBTITLE_TRANSLATE_QUEUE: str = "subtitle-ai.learning.translate.queue"
    SUBTITLE_DLQ: str = "subtitle-ai.learning.dead.queue"
    RABBITMQ_DLX: str = "dlx.exchange"
    RABBITMQ_PREFETCH: int = 1
    SUBTITLE_TRANSLATE_PREFETCH: int = 1

    AWS_S3_ENDPOINT: str | None = None
    AWS_S3_BUCKET: str
    AWS_S3_CDN_URL: str
    AWS_REGION: str
    AWS_ACCESS_KEY: str | None = None
    AWS_SECRET_KEY: str | None = None

    LLM_API_KEY: str | None = None
    LLM_BASE_URL: str = "https://openrouter.ai/api/v1"
    LLM_MODEL: str
    LLM_TIMEOUT_SECONDS: float = 180
    LLM_MAX_COMPLETION_TOKENS: int = 8000
    LLM_MAX_RETRIES: int = 2
    LLM_RETRY_DELAY_SECONDS: float = 10.0
    # Reasoning level sent to the provider (low, medium, high); empty sends nothing and the model picks its own.
    LLM_REASONING_EFFORT: str = ""
    # The longest transcript sent to the analysis call, and the answer budget of each call (capped by MAX_COMPLETION_TOKENS).
    # Reasoning models spend part of that budget thinking, so a small cap returns an empty answer.
    LLM_ANALYSIS_INPUT_CHARS: int = 12000
    LLM_ANALYSIS_MAX_TOKENS: int = 8000
    LLM_TRANSLATE_MAX_TOKENS: int = 8000
    LLM_SPLIT_MAX_TOKENS: int = 3500

    # "whisper" runs faster-whisper on this machine; "gcp" sends the audio to Google Cloud Speech-to-Text.
    ASR_ENGINE: str = "whisper"
    # Application default credentials: the service account of the VM, or GOOGLE_APPLICATION_CREDENTIALS.
    GCP_PROJECT_ID: str = ""
    GCP_STT_LOCATION: str = "us"
    GCP_STT_MODEL: str = "chirp_3"
    # Batch recognition reads the audio from Cloud Storage: a bucket the service may write to; the object is deleted after.
    GCP_STT_BUCKET: str = ""
    GCP_STT_TIMEOUT_SECONDS: float = 1800

    WHISPER_MODEL_SIZE: str = "large-v3"
    WHISPER_DEVICE: str = "auto"
    WHISPER_COMPUTE_TYPE: str = "auto"
    WHISPER_CPU_THREADS: int = 0
    WHISPER_NUM_WORKERS: int = 1
    WHISPER_BEAM_SIZE: int = 5
    WHISPER_CPU_BEAM_SIZE: int = 5
    WHISPER_PRELOAD: bool = True
    AUDIO_NORMALIZE_ENABLED: bool = True
    SOURCE_LANGUAGE_HINT: str = ""

    MAX_SUBTITLE_LINE_CHARS: int = 52
    MAX_SUBTITLE_LINES: int = 1
    MAX_SUBTITLE_CPS: int = 20
    MIN_SUBTITLE_SECONDS: float = 1.0
    FINAL_SPLIT_BATCH_SIZE: int = 20
    TRANSLATE_BATCH_SIZE: int = 20
    TRANSLATE_CONCURRENCY: int = 4
    TRANSLATE_BATCH_MAX_CHARS: int = 3000
    USE_LLM_FOR_FINAL_SUBTITLE_SPLIT: bool = False
    # Not under /tmp: a predictable name in a world-writable directory (Sonar S5443). The container runs as root.
    WORK_DIR: str = "/var/lib/cinx-subtitle-ai"
    MAX_JOB_ATTEMPTS: int = 3
    ARTIFACT_RETENTION_DAYS: int = 7
    # A job event is published after at least this many percent of progress; a failure message is cut to this length.
    PROGRESS_STEP_PERCENT: int = 5
    MAX_ERROR_MESSAGE_CHARS: int = 4000

    # The module's own .env overrides the shared env/local.env.
    model_config = SettingsConfigDict(env_file=("../env/local.env", ".env"), env_file_encoding="utf-8", extra="ignore")

    @property
    def aws_access_key_value(self) -> str | None:
        return self.AWS_ACCESS_KEY

    @property
    def aws_secret_key_value(self) -> str | None:
        return self.AWS_SECRET_KEY


settings = Settings()
