from __future__ import annotations

import hashlib
import os
import stat
from pathlib import Path
from typing import Any

import pdfplumber
import pikepdf
import pymupdf

MAX_PDF_BYTES = 50 * 1024 * 1024  # 50 MB safety cap


def get_vault_root() -> Path:
    """Cross-platform storage root (FINVAULT_STORAGE_ROOT or <user_home>/finance-vault)."""
    env_root = os.environ.get("FINVAULT_STORAGE_ROOT", "").strip()
    root = Path(env_root).expanduser() if env_root else (Path.home() / "finance-vault")
    root.mkdir(parents=True, exist_ok=True)
    if os.name == "posix":
        try:
            os.chmod(root, stat.S_IRWXU)
        except OSError:
            pass
    return root.resolve()


def _ensure_within_root(path: Path, allowed_root: Path | None = None) -> Path:
    raw_str = str(path)
    if "\x00" in raw_str:
        raise PermissionError("Path contains invalid null byte.")
    root = (allowed_root or get_vault_root()).resolve()
    resolved = path.expanduser().resolve(strict=False)
    try:
        resolved.relative_to(root)
    except ValueError as exc:
        raise PermissionError(f"Path '{resolved}' is outside the allowed vault root '{root}'.") from exc
    return resolved


def _ensure_pdf_file(path: Path) -> None:
    if path.suffix.lower() != ".pdf":
        raise ValueError("Only .pdf files are permitted.")
    size = path.stat().st_size
    if size <= 0 or size > MAX_PDF_BYTES:
        raise ValueError(f"PDF size must be between 1 byte and {MAX_PDF_BYTES} bytes.")
    with path.open("rb") as fh:
        magic = fh.read(5)
    if magic != b"%PDF-":
        raise ValueError("File is not a valid PDF document (missing %PDF- header).")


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


def unlock_pdf(
    input_path: Path,
    output_path: Path,
    candidate_passwords: list[str],
    allowed_root: Path | None = None,
) -> dict[str, Any]:
    """
    Unlock a password-protected PDF using candidate passwords in order and write the
    decrypted copy to output_path (strictly confined to allowed_root / vault root).
    """
    safe_input = _ensure_within_root(input_path, allowed_root)
    safe_output = _ensure_within_root(output_path, allowed_root)
    if not safe_input.exists():
        raise FileNotFoundError(f"Input PDF not found: {safe_input.name}")
    _ensure_pdf_file(safe_input)
    if safe_output.suffix.lower() != ".pdf":
        raise ValueError("Output path must end with .pdf.")

    safe_output.parent.mkdir(parents=True, exist_ok=True)

    def _restrict_output() -> None:
        if os.name == "posix" and safe_output.exists():
            try:
                os.chmod(safe_output, stat.S_IRUSR | stat.S_IWUSR)
            except OSError:
                pass

    # First check if already unlocked
    try:
        with pikepdf.open(safe_input) as pdf:
            pdf.save(safe_output)
        _restrict_output()
        return {
            "unlocked": True,
            "already_unlocked": True,
            "output_path": str(safe_output),
            "sha256": compute_sha256(safe_output),
        }
    except pikepdf.PasswordError:
        pass

    for idx, pw in enumerate(candidate_passwords):
        if not pw:
            continue
        try:
            with pikepdf.open(safe_input, password=pw) as pdf:
                pdf.save(safe_output)
            _restrict_output()
            return {
                "unlocked": True,
                "already_unlocked": False,
                "matched_candidate_index": idx,
                "output_path": str(safe_output),
                "sha256": compute_sha256(safe_output),
            }
        except pikepdf.PasswordError:
            continue

    raise ValueError("Unable to unlock PDF with any provided password candidate")


def extract_pdf_raw(pdf_path: Path, allowed_root: Path | None = None) -> dict[str, Any]:
    """
    Extract full text, tables, and document metadata from an unlocked PDF into
    a deterministic JSON structure for PostgreSQL JSONB storage.
    """
    safe_path = _ensure_within_root(pdf_path, allowed_root)
    if not safe_path.exists():
        raise FileNotFoundError(f"PDF not found for extraction: {safe_path.name}")
    _ensure_pdf_file(safe_path)

    with pymupdf.open(safe_path) as doc:
        page_count = doc.page_count
        metadata = dict(doc.metadata or {})

    pages: list[dict[str, Any]] = []
    with pdfplumber.open(safe_path) as plumber_doc:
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
        "file_name": safe_path.name,
        "sha256": compute_sha256(safe_path),
        "page_count": page_count,
        "metadata": metadata,
        "pages": pages,
    }
