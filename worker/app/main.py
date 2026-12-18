from __future__ import annotations

from pathlib import Path
from typing import Any

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field

from app.mailbox_service import discover_local_mailboxes, extract_local_mailbox
from app.pdf_service import extract_pdf_raw, get_vault_root, unlock_pdf

app = FastAPI(
    title="FinVault PDF & Extraction Worker",
    version="0.1.0",
    docs_url="/docs",
)


class UnlockRequest(BaseModel):
    input_path: str
    output_path: str
    candidate_passwords: list[str] = Field(default_factory=list)


class ExtractRequest(BaseModel):
    pdf_path: str


class UnlockAndExtractRequest(BaseModel):
    input_path: str
    output_path: str
    candidate_passwords: list[str] = Field(default_factory=list)


class MailboxExtractRequest(BaseModel):
    source_path: str
    after_date: str | None = None
    max_messages: int = 2000


@app.get("/health")
def health() -> dict[str, Any]:
    return {
        "status": "UP",
        "service": "finvault-worker",
        "vault_root": str(get_vault_root()),
    }


@app.post("/pdf/unlock")
def unlock_endpoint(req: UnlockRequest) -> dict[str, Any]:
    try:
        return unlock_pdf(Path(req.input_path), Path(req.output_path), req.candidate_passwords)
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc


@app.get("/mailbox/discover")
def discover_mailbox_endpoint() -> dict[str, Any]:
    return {"candidates": discover_local_mailboxes()}


@app.post("/mailbox/extract")
def extract_mailbox_endpoint(req: MailboxExtractRequest) -> dict[str, Any]:
    try:
        return extract_local_mailbox(Path(req.source_path), req.after_date, req.max_messages)
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc


@app.post("/pdf/extract")
def extract_endpoint(req: ExtractRequest) -> dict[str, Any]:
    try:
        return extract_pdf_raw(Path(req.pdf_path))
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc


@app.post("/pdf/unlock-and-extract")
def unlock_and_extract_endpoint(req: UnlockAndExtractRequest) -> dict[str, Any]:
    try:
        unlock_res = unlock_pdf(Path(req.input_path), Path(req.output_path), req.candidate_passwords)
        extracted = extract_pdf_raw(Path(req.output_path))
        return {"unlock": unlock_res, "extracted": extracted}
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc


@app.get("/mailbox/discover")
def discover_mailbox_endpoint() -> dict[str, Any]:
    return {"candidates": discover_local_mailboxes()}


@app.post("/mailbox/extract")
def extract_mailbox_endpoint(req: MailboxExtractRequest) -> dict[str, Any]:
    try:
        return extract_local_mailbox(Path(req.source_path), req.after_date, req.max_messages)
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc
