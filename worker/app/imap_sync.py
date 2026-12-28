from __future__ import annotations

import threading
from typing import Any, Dict, Optional

from app.imap_service import stream_sync_imap, test_imap_connection

_LOCK = threading.Lock()
_STOP_EVENT = threading.Event()
_STATE: Dict[str, Any] = {
    "status": "IDLE",
    "email": "",
    "host": "",
    "total": 0,
    "downloaded": 0,
    "skipped": 0,
    "errors": 0,
    "targetPath": "postgresql://db-only",
    "error": None,
    "messages": [],
}


def get_imap_progress() -> Dict[str, Any]:
    with _LOCK:
        return {k: v for k, v in _STATE.items() if k != "messages"}


def stop_imap_sync() -> Dict[str, Any]:
    _STOP_EVENT.set()
    with _LOCK:
        if _STATE["status"] == "RUNNING":
            _STATE["status"] = "STOPPED"
        return {k: v for k, v in _STATE.items() if k != "messages"}


def start_imap_sync(
    email_address: str,
    app_password: str,
    host: str = "imap.gmail.com",
    port: int = 993,
    folder: str = "INBOX",
    since_date: Optional[str] = None,
    max_messages: int = 2000,
) -> Dict[str, Any]:
    _STOP_EVENT.clear()
    with _LOCK:
        _STATE.update({
            "status": "RUNNING",
            "email": email_address,
            "host": host,
            "total": 0,
            "downloaded": 0,
            "skipped": 0,
            "errors": 0,
            "targetPath": "postgresql://db-only",
            "error": None,
            "messages": [],
        })

    def _worker() -> None:
        try:
            res = stream_sync_imap(
                email_address=email_address,
                password=app_password,
                host=host,
                port=port,
                folder=folder,
                after_date=since_date,
                max_messages=min(max_messages or 500, 2000),
                include_bodies=True,
            )
            with _LOCK:
                if _STOP_EVENT.is_set():
                    _STATE["status"] = "STOPPED"
                else:
                    _STATE["status"] = "COMPLETED"
                    _STATE["total"] = res.get("headersScanned", 0)
                    _STATE["downloaded"] = res.get("matchedFinance", 0)
                    _STATE["skipped"] = res.get("skippedNonFinance", 0)
                    _STATE["messages"] = res.get("messages", [])
        except Exception as exc:
            with _LOCK:
                _STATE["status"] = "FAILED"
                _STATE["errors"] = 1
                _STATE["error"] = str(exc)

    threading.Thread(target=_worker, daemon=True).start()
    return get_imap_progress()
