from __future__ import annotations

import hmac
import os
from pathlib import Path
from typing import Any, List, Optional

from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field

from app.imap_service import (
    detect_imap_settings,
    list_provider_presets,
    stream_sync_imap,
    test_imap_connection,
)
from app.imap_sync import (
    get_imap_progress,
    start_imap_sync,
    stop_imap_sync,
)
from app.mailbox_service import (
    close_mailbox_session,
    discover_local_mailboxes,
    extract_local_mailbox,
    get_extract_progress,
    open_mailbox_session,
    read_mailbox_batch,
)
from app.mailcraft_bridge import (
    get_install_status as get_mailcraft_install_status,
    get_mailcraft_status,
    launch_mailcraft,
    start_install_mailcraft,
)
from app.pdf_service import extract_pdf_raw, get_vault_root, unlock_pdf
from app.self_mail import (
    build_self_update_eml,
    send_self_mail_smtp,
    send_self_mail_via_mailcraft,
    try_import_draft_mailcraft_cli,
)

app = FastAPI(
    title="FinVault PDF, IMAP & Extraction Worker",
    version="0.2.0",
    docs_url="/docs",
)

SERVICE_TOKEN = os.environ.get("FINVAULT_WORKER_TOKEN", "").strip()
_extra_hosts = {h.strip().lower() for h in os.environ.get("FINVAULT_ALLOWED_HOSTS", "").split(",") if h.strip()}
ALLOWED_HOSTS = {"127.0.0.1", "localhost", "[::1]", "testserver"} | _extra_hosts


@app.middleware("http")
async def security_middleware(request: Request, call_next):
    host_header = (request.headers.get("host") or "").strip().lower()
    if host_header.startswith("["):
        host_only = host_header.split("]")[0] + "]"
    elif ":" in host_header:
        host_only = host_header.rsplit(":", 1)[0]
    else:
        host_only = host_header
    if host_only and host_only not in ALLOWED_HOSTS:
        return JSONResponse(status_code=403, content={"detail": "Forbidden host header"})

    path = request.url.path
    if SERVICE_TOKEN and path != "/health":
        supplied = (request.headers.get("x-finvault-token") or "").strip()
        if not hmac.compare_digest(supplied, SERVICE_TOKEN):
            return JSONResponse(status_code=401, content={"detail": "Invalid or missing worker token"})

    response = await call_next(request)
    response.headers["X-Content-Type-Options"] = "nosniff"
    response.headers["X-Frame-Options"] = "DENY"
    response.headers["Referrer-Policy"] = "no-referrer"
    response.headers["Cache-Control"] = "no-store"
    return response


class UnlockRequest(BaseModel):
    input_path: str
    output_path: str
    candidate_passwords: List[str] = Field(default_factory=list)


class ExtractRequest(BaseModel):
    pdf_path: str


class UnlockAndExtractRequest(BaseModel):
    input_path: str
    output_path: str
    candidate_passwords: List[str] = Field(default_factory=list)


class MailboxExtractRequest(BaseModel):
    source_path: str
    after_date: Optional[str] = None
    max_messages: int = 2000


class MailboxSessionOpenRequest(BaseModel):
    source_path: str
    after_date: Optional[str] = None
    known_pdf_hashes: List[str] = Field(default_factory=list)
    known_msg_ids: List[str] = Field(default_factory=list)


class ImapConnectRequest(BaseModel):
    email: str
    app_password: Optional[str] = None
    password: Optional[str] = None
    oauth_access_token: Optional[str] = None
    host: Optional[str] = None
    port: Optional[int] = None
    folder: str = "INBOX"
    since_date: Optional[str] = None
    after_date: Optional[str] = None
    last_uid: int = 0
    expected_uid_validity: Optional[int] = None
    max_messages: int = 500
    include_bodies: bool = True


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
    except PermissionError as exc:
        raise HTTPException(status_code=403, detail=str(exc)) from exc
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc


@app.post("/pdf/extract")
def extract_endpoint(req: ExtractRequest) -> dict[str, Any]:
    try:
        return extract_pdf_raw(Path(req.pdf_path))
    except PermissionError as exc:
        raise HTTPException(status_code=403, detail=str(exc)) from exc
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc


@app.post("/pdf/unlock-and-extract")
def unlock_and_extract_endpoint(req: UnlockAndExtractRequest) -> dict[str, Any]:
    try:
        unlock_res = unlock_pdf(Path(req.input_path), Path(req.output_path), req.candidate_passwords)
        extracted = extract_pdf_raw(Path(req.output_path))
        return {"unlock": unlock_res, "extracted": extracted}
    except PermissionError as exc:
        raise HTTPException(status_code=403, detail=str(exc)) from exc
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc


@app.get("/mailbox/progress")
def mailbox_progress_endpoint() -> dict[str, Any]:
    return get_extract_progress()


@app.get("/imap/providers")
def imap_providers_endpoint() -> dict[str, Any]:
    return {"providers": list_provider_presets()}


@app.get("/imap/detect")
def imap_detect_endpoint(email: str) -> dict[str, Any]:
    try:
        return detect_imap_settings(email)
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc


@app.post("/imap/test")
def imap_test_endpoint(req: ImapConnectRequest) -> dict[str, Any]:
    pw = (req.password or req.app_password or "").strip()
    token = (req.oauth_access_token or "").strip() or None
    try:
        return test_imap_connection(req.email, pw, req.host, req.port, req.folder, oauth_access_token=token)
    except PermissionError as exc:
        raise HTTPException(status_code=403, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc
    except Exception:
        raise HTTPException(status_code=401, detail="IMAP login or TLS connection failed.")


@app.post("/imap/stream-sync")
def imap_stream_sync_endpoint(req: ImapConnectRequest) -> dict[str, Any]:
    pw = (req.password or req.app_password or "").strip()
    token = (req.oauth_access_token or "").strip() or None
    try:
        return stream_sync_imap(
            email_address=req.email,
            password=pw,
            host=req.host,
            port=req.port,
            folder=req.folder,
            after_date=req.after_date or req.since_date,
            last_uid=req.last_uid,
            expected_uid_validity=req.expected_uid_validity,
            max_messages=req.max_messages,
            include_bodies=req.include_bodies,
            oauth_access_token=token,
        )
    except PermissionError as exc:
        raise HTTPException(status_code=403, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc
    except Exception:
        raise HTTPException(status_code=502, detail="IMAP streaming sync failed.")


@app.post("/imap/sync")
def imap_sync_endpoint(req: ImapConnectRequest) -> dict[str, Any]:
    pw = (req.password or req.app_password or "").strip()
    if req.password is not None and req.app_password is None:
        # Direct synchronous stream mode
        return imap_stream_sync_endpoint(req)
    try:
        return start_imap_sync(
            req.email,
            pw,
            req.host or "imap.gmail.com",
            req.port or 993,
            req.folder,
            req.since_date or req.after_date,
            req.max_messages,
        )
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
    except PermissionError as exc:
        raise HTTPException(status_code=403, detail=str(exc)) from exc
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc


@app.get("/mailbox/session/batch")
def mailbox_session_batch_endpoint(offset: int = 0, limit: int = 1) -> dict[str, Any]:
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
    except PermissionError as exc:
        raise HTTPException(status_code=403, detail=str(exc)) from exc
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc


class MailCraftInstallRequest(BaseModel):
    target: str = "app"


@app.get("/mailcraft/status")
def mailcraft_status_endpoint() -> dict[str, Any]:
    return get_mailcraft_status()


@app.post("/mailcraft/install")
def mailcraft_install_endpoint(req: MailCraftInstallRequest) -> dict[str, Any]:
    try:
        return start_install_mailcraft(target=req.target)
    except Exception as exc:
        raise HTTPException(status_code=500, detail=str(exc)) from exc


@app.get("/mailcraft/install/status")
def mailcraft_install_status_endpoint() -> dict[str, Any]:
    return get_mailcraft_install_status()


@app.post("/mailcraft/open")
def mailcraft_open_endpoint() -> dict[str, Any]:
    try:
        return launch_mailcraft()
    except FileNotFoundError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except RuntimeError as exc:
        raise HTTPException(status_code=409, detail=str(exc)) from exc
    except Exception as exc:
        raise HTTPException(status_code=500, detail=str(exc)) from exc


class SelfMailSendRequest(BaseModel):
    smtp_host: Optional[str] = None
    smtp_port: Optional[int] = None
    smtp_user: Optional[str] = None
    smtp_password: Optional[str] = None
    from_email: str
    to_email: str
    subject: str
    body_text: str
    use_ssl: Optional[bool] = None
    use_mailcraft_cli: bool = False
    import_to_mailcraft: bool = False
    mailbox_path: Optional[str] = None
    attachments: Optional[list[dict[str, str]]] = None


@app.post("/mailcraft/send-self-mail")
def mailcraft_send_self_mail_endpoint(req: SelfMailSendRequest) -> dict[str, Any]:
    if req.smtp_host and req.smtp_user and req.smtp_password:
        try:
            return send_self_mail_smtp(
                smtp_host=req.smtp_host,
                smtp_port=req.smtp_port or 465,
                smtp_user=req.smtp_user,
                smtp_password=req.smtp_password,
                from_email=req.from_email,
                to_email=req.to_email,
                subject=req.subject,
                body_text=req.body_text,
                use_ssl=req.use_ssl,
                attachments=req.attachments,
            )
        except ValueError as exc:
            raise HTTPException(status_code=422, detail=str(exc)) from exc
        except Exception as exc:
            raise HTTPException(status_code=502, detail=f"SMTP send failed: {exc}") from exc

    if req.use_mailcraft_cli:
        try:
            return send_self_mail_via_mailcraft(
                mailbox_path=req.mailbox_path or "",
                from_email=req.from_email,
                to_email=req.to_email,
                subject=req.subject,
                body_text=req.body_text,
                attachments=req.attachments,
            )
        except ValueError as exc:
            raise HTTPException(status_code=422, detail=str(exc)) from exc
        except Exception as exc:
            return {
                "sent": False,
                "channel": "MAILCRAFT_ERROR",
                "error": str(exc),
                "message": f"MailCraft send failed: {exc}",
            }

    if req.import_to_mailcraft and req.mailbox_path:
        eml = build_self_update_eml(req.from_email, req.to_email, req.subject, req.body_text, attachments=req.attachments)
        res = try_import_draft_mailcraft_cli(req.mailbox_path, eml)
        return {"sent": False, "channel": "MAILCRAFT_IMPORT" if res.get("imported") else "MANUAL_DRAFT", **res}

    return {"sent": False, "channel": "MANUAL_DRAFT", "message": "No MailCraft mailbox or SMTP credentials available."}
