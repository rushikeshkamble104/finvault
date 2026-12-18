from __future__ import annotations

import hashlib
from pathlib import Path
from typing import Any

import pdfplumber
import pikepdf
import pymupdf


def get_vault_root() -> Path:
    """Cross-platform storage root (<user_home>/finance-vault)."""
    root = Path.home() / "finance-vault"
    root.mkdir(parents=True, exist_ok=True)
    return root


def compute_sha256(file_path: Path) -> str:
    digest = hashlib.sha256()
    with file_path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def build_statement_folder(bank_name: str, product_name: str, period_ym: str) -> Path:
    """Deterministic folder layout: <vault_root>/<Bank_Name>/<Product_Name>/<YYYY_MM>/."""
    safe = lambda s: "".join(c if c.isalnum() or c in ("-", "_") else "_" for c in s.strip())
    folder = get_vault_root() / safe(bank_name) / safe(product_name) / safe(period_ym)
    folder.mkdir(parents=True, exist_ok=True)
    return folder


def unlock_pdf(input_path: Path, output_path: Path, candidate_passwords: list[str]) -> dict[str, Any]:
    """
    Unlock a password-protected PDF using candidate passwords in order and write the
    decrypted copy to output_path.
    """
    if not input_path.exists():
        raise FileNotFoundError(f"Input PDF not found: {input_path}")

    output_path.parent.mkdir(parents=True, exist_ok=True)

    # First check if already unlocked
    try:
        with pikepdf.open(input_path) as pdf:
            pdf.save(output_path)
        return {
            "unlocked": True,
            "already_unlocked": True,
            "output_path": str(output_path),
            "sha256": compute_sha256(output_path),
        }
    except pikepdf.PasswordError:
        pass

    for idx, pw in enumerate(candidate_passwords):
        if not pw:
            continue
        try:
            with pikepdf.open(input_path, password=pw) as pdf:
                pdf.save(output_path)
            return {
                "unlocked": True,
                "already_unlocked": False,
                "matched_candidate_index": idx,
                "output_path": str(output_path),
                "sha256": compute_sha256(output_path),
            }
        except pikepdf.PasswordError:
            continue

    raise ValueError("Unable to unlock PDF with any provided password candidate")


def extract_pdf_raw(pdf_path: Path) -> dict[str, Any]:
    """
    Extract full text, tables, and document metadata from an unlocked PDF into
    a deterministic JSON structure for PostgreSQL JSONB storage.
    """
    if not pdf_path.exists():
        raise FileNotFoundError(f"PDF not found for extraction: {pdf_path}")

    with pymupdf.open(pdf_path) as doc:
        page_count = doc.page_count
        metadata = dict(doc.metadata or {})

    pages: list[dict[str, Any]] = []
    with pdfplumber.open(pdf_path) as plumber_doc:
        for page_num, page in enumerate(plumber_doc.pages, start=1):
            text = page.extract_text() or ""
            tables = page.extract_tables() or []
            pages.append(
                {
                    "page": page_num,
                    "text": text,
                    "tables": tables,
                }
            )

    return {
        "file_name": pdf_path.name,
        "sha256": compute_sha256(pdf_path),
        "page_count": page_count,
        "metadata": metadata,
        "pages": pages,
    }
