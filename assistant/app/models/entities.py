from datetime import datetime

from sqlalchemy import Boolean, DateTime, Float, ForeignKey, Index, Integer, String, Text, UniqueConstraint
from sqlalchemy.orm import Mapped, mapped_column

from app.core.database import Base


class ModelProvider(Base):
    """Where models are served from. The three first-party kinds exist once each; an OpenAI-compatible server may be added many times."""

    __tablename__ = "model_provider"

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    kind: Mapped[str] = mapped_column(String(20))
    label: Mapped[str] = mapped_column(String(80))
    # only an openai_compatible provider has one, and only an admin sets it
    base_url: Mapped[str | None] = mapped_column(String(300), nullable=True)
    # the platform's key, sealed by the vault; empty until an admin enters one
    key_cipher: Mapped[str | None] = mapped_column(Text, nullable=True)
    key_last4: Mapped[str | None] = mapped_column(String(4), nullable=True)
    enabled: Mapped[bool] = mapped_column(Boolean, default=True)
    updated_by: Mapped[str | None] = mapped_column(String(64), nullable=True)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class ModelEntry(Base):
    """One model of a provider, and the two ways it may run: on the platform's key (credits) or on the user's own key."""

    __tablename__ = "model_entry"
    __table_args__ = (
        UniqueConstraint("provider_id", "model_name", name="uq_model_entry_provider_name"),
        Index("ix_model_entry_tier", "serves_tier"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    provider_id: Mapped[str] = mapped_column(ForeignKey("model_provider.id", ondelete="CASCADE"))
    model_name: Mapped[str] = mapped_column(String(120))
    label: Mapped[str] = mapped_column(String(80))
    # off | on | low | medium | high; null leaves the provider's default
    thinking: Mapped[str | None] = mapped_column(String(10), nullable=True)
    input_weight: Mapped[float] = mapped_column(Float, default=1.0)
    output_weight: Mapped[float] = mapped_column(Float, default=4.0)
    context_window: Mapped[int | None] = mapped_column(Integer, nullable=True)
    max_output_tokens: Mapped[int | None] = mapped_column(Integer, nullable=True)
    platform_enabled: Mapped[bool] = mapped_column(Boolean, default=False)
    own_key_enabled: Mapped[bool] = mapped_column(Boolean, default=False)
    # default | fast: the entry "Tự động" uses for that tier; at most one entry per tier
    serves_tier: Mapped[str | None] = mapped_column(String(10), nullable=True)
    updated_by: Mapped[str | None] = mapped_column(String(64), nullable=True)
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class UserModelKey(Base):
    """A user's own API key for one first-party provider, sealed; deleted outright when the user removes it."""

    __tablename__ = "user_model_key"
    __table_args__ = (UniqueConstraint("user_id", "provider_kind", name="uq_user_model_key_provider"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    user_id: Mapped[str] = mapped_column(String(64))
    provider_kind: Mapped[str] = mapped_column(String(20))
    key_cipher: Mapped[str] = mapped_column(Text)
    key_last4: Mapped[str] = mapped_column(String(4))
    # VALID | INVALID: the provider refused it during a turn and the user must replace it
    status: Mapped[str] = mapped_column(String(10))
    validated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class UserModelPreference(Base):
    """The model the user picked last: the default of a new conversation and of work started outside the chat."""

    __tablename__ = "user_model_preference"

    user_id: Mapped[str] = mapped_column(String(64), primary_key=True)
    model_ref: Mapped[str] = mapped_column(String(60))
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
