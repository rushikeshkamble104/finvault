from __future__ import annotations

from pathlib import Path
from typing import Any

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field

from app.imap_sync import (
    get_imap_progress,
    start_imap_sync,
    stop_imap_sync,
    test_imap_connection,
)
from app.mailbox_service import (
    close_mailbox_session,
    discover_local_mailboxes,
    extract_local_mailbox,
    get_extract_progress,
    open_mailbox_session,
    read_mailbox_batch,
)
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


class MailboxSessionOpenRequest(BaseModel):
    source_path: str
    after_date: str | None = None
    known_pdf_hashes: list[str] = Field(default_factory=list)
    known_msg_ids: list[str] = Field(default_factory=list)


class ImapConnectRequest(BaseModel):
    email: str
    app_password: str
    host: str = "imap.gmail.com"
    port: int = 993
    folder: str = "INBOX"
    since_date: str | None = None
    max_messages: int = 20000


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


@app.get("/mailbox/progress")
def mailbox_progress_endpoint() -> dict[str, Any]:
    return get_extract_progress()


@app.post("/imap/test")
def imap_test_endpoint(req: ImapConnectRequest) -> dict[str, Any]:
    try:
        return test_imap_connection(req.email, req.app_password, req.host, req.port, req.folder)
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.post("/imap/sync")
def imap_sync_endpoint(req: ImapConnectRequest) -> dict[str, Any]:
    try:
        return start_imap_sync(req.email, req.app_password, req.host, req.port, req.folder, req.since_date, req.max_messages)
    except Exception as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.get("/imap/progress")
def imap_progress_endpoint() -> dict[str, Any]:
    return get_imap_progress()


@app.post("/imap/stop")
def imap_stop_endpoint() -> dict[str, Any]:
    return stop_imap_sync()


@app.post("/mailbox/session/open")
def mailbox_session_open_endpoint(req: MailboxSessionOpenRequest) -> dict[str, Any]:
    try:
        return open_mailbox_session(
            Path(req.source_path),
            req.after_date,
            req.known_pdf_hashes,
            req.known_msg_ids,
        )
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc


@app.get("/mailbox/session/batch")
def mailbox_session_batch_endpoint(offset: int = 0, limit: int = 250) -> dict[str, Any]:
    return read_mailbox_batch(offset, limit)


@app.post("/mailbox/session/close")
def mailbox_session_close_endpoint() -> dict[str, Any]:
    return close_mailbox_session()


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
