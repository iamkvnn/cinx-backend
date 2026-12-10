"""Plain text out of an instructor's PDF, DOCX or PPTX, unit by unit so a passage can name its page or slide."""

import io
from dataclasses import dataclass


class UnsupportedMaterial(ValueError):
    """Not a PDF, DOCX or PPTX, or a file the library cannot open."""


@dataclass(frozen=True)
class Unit:
    # "p.3" for a PDF page, "slide 4" for a slide, "§12" for a DOCX paragraph group
    locator: str
    text: str


PDF = "application/pdf"
DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
SUPPORTED = {PDF, DOCX, PPTX}
# DOCX has no pages; paragraphs are grouped so a locator still points near the text
DOCX_GROUP = 8


def kind_of(content_type: str, file_name: str) -> str:
    name = file_name.lower()
    if content_type == PDF or name.endswith(".pdf"):
        return PDF
    if content_type == DOCX or name.endswith(".docx"):
        return DOCX
    if content_type == PPTX or name.endswith(".pptx"):
        return PPTX
    raise UnsupportedMaterial("Only PDF, DOCX and PPTX files are read")


def extract(content: bytes, content_type: str, file_name: str) -> list[Unit]:
    kind = kind_of(content_type, file_name)
    try:
        if kind == PDF:
            return _pdf(content)
        if kind == DOCX:
            return _docx(content)
        return _pptx(content)
    except UnsupportedMaterial:
        raise
    except Exception as exc:  # the libraries raise many types for a damaged file
        raise UnsupportedMaterial(f"The file could not be read: {type(exc).__name__}") from exc


def _pdf(content: bytes) -> list[Unit]:
    from pypdf import PdfReader

    reader = PdfReader(io.BytesIO(content))
    units = [Unit(f"p.{i + 1}", (page.extract_text() or "").strip()) for i, page in enumerate(reader.pages)]
    return [u for u in units if u.text]


def _docx(content: bytes) -> list[Unit]:
    from docx import Document

    paragraphs = [p.text.strip() for p in Document(io.BytesIO(content)).paragraphs if p.text.strip()]
    return [Unit(f"§{i + 1}", "\n".join(paragraphs[i:i + DOCX_GROUP])) for i in range(0, len(paragraphs), DOCX_GROUP)]


def _pptx(content: bytes) -> list[Unit]:
    from pptx import Presentation

    units = []
    for index, slide in enumerate(Presentation(io.BytesIO(content)).slides):
        texts = [shape.text_frame.text.strip() for shape in slide.shapes if getattr(shape, "has_text_frame", False)]
        notes = slide.notes_slide.notes_text_frame.text.strip() if slide.has_notes_slide else ""
        text = "\n".join(t for t in [*texts, notes] if t)
        if text:
            units.append(Unit(f"slide {index + 1}", text))
    return units
