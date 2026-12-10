"""The model catalog and users' own API keys.

Providers and their models are rows an admin edits; a user's key for a first-party provider is stored sealed.
The three first-party providers are seeded without a platform key, with their current models offered to users who
bring their own key.

Revision ID: 0018_models
Revises: 0017_lesson_draft_job
"""

from datetime import datetime, timezone

from alembic import op
import sqlalchemy as sa


revision = "0018_models"
down_revision = "0017_lesson_draft_job"
branch_labels = None
depends_on = None

# (provider id, kind, label)
PROVIDERS = [
    ("anthropic", "anthropic", "Claude (Anthropic)"),
    ("openai", "openai", "ChatGPT (OpenAI)"),
    ("google", "google", "Gemini (Google)"),
]
# (entry id, provider id, model name, label, context window): ids and windows from each provider's models page, 2026-11-27
ENTRIES = [
    ("claude-sonnet-5-5", "anthropic", "claude-sonnet-5-5", "Claude Sonnet 5.5", 1_000_000),
    ("claude-opus-5-5", "anthropic", "claude-opus-5-5", "Claude Opus 5.5", 1_000_000),
    ("claude-haiku-5-5", "anthropic", "claude-haiku-5-5", "Claude Haiku 5.5", 1_000_000),
    ("gpt-6-2-astra", "openai", "gpt-6.2-astra", "GPT-6.2 Astra", 1_050_000),
    ("gpt-6-2-sol", "openai", "gpt-6.2-sol", "GPT-6.2 Sol", 1_050_000),
    ("gpt-6-luna", "openai", "gpt-6-luna", "GPT-6 Luna", 1_050_000),
    ("gemini-4-neon", "google", "gemini-4-neon", "Gemini 4 Neon", 1_048_576),
    ("gemini-4-hydrogen", "google", "gemini-4-hydrogen", "Gemini 4 Hydrogen", 1_048_576),
]


def upgrade() -> None:
    provider = op.create_table(
        "model_provider",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("kind", sa.String(20), nullable=False),
        sa.Column("label", sa.String(80), nullable=False),
        sa.Column("base_url", sa.String(300), nullable=True),
        sa.Column("key_cipher", sa.Text, nullable=True),
        sa.Column("key_last4", sa.String(4), nullable=True),
        sa.Column("enabled", sa.Boolean, nullable=False, server_default=sa.true()),
        sa.Column("updated_by", sa.String(64), nullable=True),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
    )
    entry = op.create_table(
        "model_entry",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("provider_id", sa.String(36), sa.ForeignKey("model_provider.id", ondelete="CASCADE"), nullable=False),
        sa.Column("model_name", sa.String(120), nullable=False),
        sa.Column("label", sa.String(80), nullable=False),
        sa.Column("thinking", sa.String(10), nullable=True),
        sa.Column("input_weight", sa.Float, nullable=False, server_default="1"),
        sa.Column("output_weight", sa.Float, nullable=False, server_default="4"),
        sa.Column("context_window", sa.Integer, nullable=True),
        sa.Column("max_output_tokens", sa.Integer, nullable=True),
        sa.Column("platform_enabled", sa.Boolean, nullable=False, server_default=sa.false()),
        sa.Column("own_key_enabled", sa.Boolean, nullable=False, server_default=sa.false()),
        sa.Column("serves_tier", sa.String(10), nullable=True),
        sa.Column("updated_by", sa.String(64), nullable=True),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
        sa.UniqueConstraint("provider_id", "model_name", name="uq_model_entry_provider_name"),
    )
    op.create_index("ix_model_entry_tier", "model_entry", ["serves_tier"])
    op.create_table(
        "user_model_key",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(64), nullable=False),
        sa.Column("provider_kind", sa.String(20), nullable=False),
        sa.Column("key_cipher", sa.Text, nullable=False),
        sa.Column("key_last4", sa.String(4), nullable=False),
        sa.Column("status", sa.String(10), nullable=False),
        sa.Column("validated_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.UniqueConstraint("user_id", "provider_kind", name="uq_user_model_key_provider"),
    )
    op.create_table(
        "user_model_preference",
        sa.Column("user_id", sa.String(64), primary_key=True),
        sa.Column("model_ref", sa.String(60), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
    )
    op.add_column("agent_session", sa.Column("model_ref", sa.String(60), nullable=True))
    op.add_column("lesson_draft", sa.Column("model_ref", sa.String(60), nullable=True))

    now = datetime.now(timezone.utc)
    op.bulk_insert(provider, [{"id": pid, "kind": kind, "label": label, "enabled": True, "updated_at": now}
                              for pid, kind, label in PROVIDERS])
    op.bulk_insert(entry, [{"id": eid, "provider_id": pid, "model_name": name, "label": label, "context_window": window,
                            "input_weight": 1.0, "output_weight": 4.0, "platform_enabled": False, "own_key_enabled": True,
                            "updated_at": now}
                           for eid, pid, name, label, window in ENTRIES])


def downgrade() -> None:
    op.drop_column("lesson_draft", "model_ref")
    op.drop_column("agent_session", "model_ref")
    op.drop_table("user_model_preference")
    op.drop_table("user_model_key")
    op.drop_index("ix_model_entry_tier", table_name="model_entry")
    op.drop_table("model_entry")
    op.drop_table("model_provider")
