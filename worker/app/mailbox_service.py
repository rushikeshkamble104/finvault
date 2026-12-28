from __future__ import annotations

import base64
from concurrent.futures import ThreadPoolExecutor
import email
import threading
from email import policy
from email.utils import parsedate_to_datetime
import hashlib
import html
import json
import mailbox
import os
from datetime import date, datetime, timezone
from pathlib import Path
import re
import struct
from typing import Any

FINANCE_KEYWORDS = (
    "statement",
    "credit card",
    "debit",
    "credited",
    "debited",
    "transaction",
    "upi",
    "hdfc",
    "icici",
    "sbi",
    "axis",
    "kotak",
    "indusind",
    "idfc",
    "hsbc",
    "standard chartered",
    "stanchart",
    "scapia",
    "federal bank",
    "sbm bank",
    "au bank",
    "au small finance",
    "slice",
    "jupiter",
    "paytm bank",
    "paytm payments",
    "experian",
    "cibil",
    "cdsl",
    "nsdl",
    "cas",
    "mutual fund",
    "folio",
    "fixed deposit",
    "recurring deposit",
    "e-account",
    "e-statement",
    "payment advice",
    "oracle",
    "inr",
    "usd",
    "sgd",
    "₹",
)

FINANCE_RE = re.compile(
    r"(?:"
    + "|".join(re.escape(k) if k == "₹" else rf"\b{re.escape(k)}\b" for k in FINANCE_KEYWORDS)
    + r"|\brs\.?\s*\d"
    + r")",
    re.IGNORECASE,
)

MAILCRAFT_INDEX_PREFIX = b"MailCraft index\n"
_BLOB_SHA_RE = re.compile(r"^[0-9a-fA-F]{40,64}$")
MAX_ATTACHMENT_BYTES = 25 * 1024 * 1024
HTML_TAG_RE = re.compile(r"<[^>]+>")
STYLE_SCRIPT_RE = re.compile(r"(?is)<(head|style|script)\b[^>]*>.*?</\1>")
WS_RE = re.compile(r"\s+")


def _strip_html(raw: str) -> str:
    if not raw:
        return ""
    cleaned = STYLE_SCRIPT_RE.sub(" ", raw)
    cleaned = HTML_TAG_RE.sub(" ", cleaned)
    cleaned = html.unescape(cleaned)
    return WS_RE.sub(" ", cleaned).strip()


def _parse_after_date(after_date: str | None) -> datetime | None:
    if not after_date or not after_date.strip():
        return None
    d = date.fromisoformat(after_date.strip())
    return datetime(d.year, d.month, d.day, tzinfo=timezone.utc)


def _parse_any_timestamp(value: Any) -> datetime | None:
    if value is None:
        return None
    if isinstance(value, (int, float)):
        # MailCraft / Unix timestamps can be seconds or milliseconds
        ts = float(value)
        if ts > 1e12:
            ts /= 1000.0
        try:
            return datetime.fromtimestamp(ts, tz=timezone.utc)
        except (OSError, OverflowError, ValueError):
            return None
    if isinstance(value, dict):
        for k in ("secs", "seconds", "timestamp", "epoch", "ms", "millis", "utc"):
            if k in value:
                return _parse_any_timestamp(value[k])
        return None
    text = str(value).strip()
    if not text:
        return None
    try:
        iso = text.replace("Z", "+00:00")
        dt = datetime.fromisoformat(iso)
        return dt if dt.tzinfo else dt.replace(tzinfo=timezone.utc)
    except ValueError:
        pass
    try:
        dt = parsedate_to_datetime(text)
        return dt if dt.tzinfo else dt.replace(tzinfo=timezone.utc)
    except (TypeError, ValueError):
        return None


def _normalize_local_msg_id(raw_id: str) -> str:
    candidate = f"local:{raw_id.strip()}"
    if len(candidate) <= 120:
        return candidate
    digest = hashlib.sha256(candidate.encode("utf-8")).hexdigest()[:32]
    return f"local:{digest}"
NOISE_SENDER_RE = re.compile(
    r"(?:newsletter|digest|foundit|naukri|linkedin|techgig|quora|medium\.com|substack|coursera|udemy|internshala|unstop|monsterindia|shine\.com)",
    re.IGNORECASE,
)


def _is_noise_sender(sender: str, subject: str, has_pdf: bool) -> bool:
    if has_pdf:
        return False
    return bool(NOISE_SENDER_RE.search(f"{sender} {subject}"))


def _is_finance_candidate(subject: str, sender: str, body_text: str, pdfs: list[dict[str, str]]) -> bool:
    if pdfs:
        return True
    haystack = f"{sender}\n{subject}\n{body_text[:2500]}"
    return bool(FINANCE_RE.search(haystack))


def _format_address(addr: Any) -> str:
    if isinstance(addr, dict):
        name = str(addr.get("name") or "").strip()
        email_addr = str(addr.get("address") or addr.get("email") or "").strip()
        if name and email_addr:
            return f"{name} <{email_addr}>"
        return email_addr or name
    return str(addr or "").strip()


_SESSION_LOCK = threading.Lock()


def _normalize_mailcraft_message(
    msg: dict[str, Any],
    idx: int,
    stem: str,
    after_dt: datetime | None,
    blobs_dir: Path | None = None,
    blobs_meta: dict[str, Any] | None = None,
    seen_pdf_hashes: set[str] | None = None,
    seen_msg_ids: set[str] | None = None,
) -> dict[str, Any] | None:
    dt = _parse_any_timestamp(msg.get("received") or msg.get("date"))
    if after_dt and dt and dt < after_dt:
        return None

    subject = str(msg.get("subject") or "").strip()
    raw_from = msg.get("from")
    if isinstance(raw_from, list):
        sender = ", ".join(_format_address(a) for a in raw_from if a)
    else:
        sender = _format_address(raw_from)

    msg_id = str(msg.get("messageId") or msg.get("message_id") or f"mc-{stem}-{msg.get('id', idx)}")
    norm_msg_id = _normalize_local_msg_id(msg_id)

    pdf_att_specs = [
        (att_idx, att)
        for att_idx, att in enumerate(msg.get("attachments") or [])
        if isinstance(att, dict)
        and (
            str(att.get("name") or att.get("filename") or "").strip().lower().endswith(".pdf")
            or str(att.get("mime") or "").lower() == "application/pdf"
        )
    ]

    # Fast skip: promotional newsletters without PDF attachments
    if _is_noise_sender(sender, subject, bool(pdf_att_specs)):
        return None
    # Fast skip: already-archived email without PDF attachments
    if not pdf_att_specs and seen_msg_ids is not None:
        with _SESSION_LOCK:
            if norm_msg_id in seen_msg_ids:
                return None

    body_obj = msg.get("body") if isinstance(msg.get("body"), dict) else {}
    plain = str(body_obj.get("text") or "").strip()
    html_part = str(body_obj.get("html") or "").strip()

    if blobs_dir and blobs_meta:
        if not plain and isinstance(blobs_meta.get("text"), list) and blobs_meta["text"]:
            plain_bytes = _read_blob(blobs_dir, blobs_meta["text"][0])
            if plain_bytes:
                plain = plain_bytes.decode("utf-8", errors="replace").strip()
        if not html_part and isinstance(blobs_meta.get("html"), list) and blobs_meta["html"]:
            html_bytes = _read_blob(blobs_dir, blobs_meta["html"][0])
            if html_bytes:
                html_part = html_bytes.decode("utf-8", errors="replace").strip()

    body_text = plain if plain else _strip_html(html_part)

    pdfs: list[dict[str, str]] = []
    blob_atts = blobs_meta.get("attachments") if (blobs_meta and isinstance(blobs_meta.get("attachments"), list)) else []

    # Fast pre-check before reading PDF blobs from disk
    if not pdf_att_specs and not _is_finance_candidate(subject, sender, body_text, []):
        return None

    for att_idx, att in pdf_att_specs:
        fname = str(att.get("name") or att.get("filename") or "attachment.pdf").strip() or "attachment.pdf"
        raw_b64 = att.get("data")
        b64_str = ""
        blob_sha = ""
        if isinstance(raw_b64, list) and raw_b64:
            raw_bytes = bytes(raw_b64)
            blob_sha = hashlib.sha256(raw_bytes).hexdigest()
            if seen_pdf_hashes is not None:
                with _SESSION_LOCK:
                    if blob_sha in seen_pdf_hashes:
                        continue
            b64_str = base64.b64encode(raw_bytes).decode("ascii")
        elif isinstance(raw_b64, str) and raw_b64.strip():
            b64_str = raw_b64.strip()
        elif blobs_dir and att_idx < len(blob_atts) and isinstance(blob_atts[att_idx], list) and blob_atts[att_idx]:
            blob_sha = str(blob_atts[att_idx][0] or "").lower()
            if seen_pdf_hashes is not None and blob_sha:
                with _SESSION_LOCK:
                    if blob_sha in seen_pdf_hashes:
                        continue
            blob_bytes = _read_blob(blobs_dir, blob_sha)
            if blob_bytes:
                actual_sha = hashlib.sha256(blob_bytes).hexdigest()
                if seen_pdf_hashes is not None:
                    with _SESSION_LOCK:
                        if actual_sha in seen_pdf_hashes:
                            if blob_sha:
                                seen_pdf_hashes.add(blob_sha)
                            continue
                blob_sha = actual_sha
                b64_str = base64.b64encode(blob_bytes).decode("ascii")
        if b64_str:
            if seen_pdf_hashes is not None and blob_sha:
                with _SESSION_LOCK:
                    seen_pdf_hashes.add(blob_sha)
            pdfs.append({"fileName": fname, "dataBase64": b64_str})

    if not pdfs and seen_msg_ids is not None:
        with _SESSION_LOCK:
            if norm_msg_id in seen_msg_ids:
                return None
    if not _is_finance_candidate(subject, sender, body_text, pdfs):
        return None

    if seen_msg_ids is not None:
        with _SESSION_LOCK:
            seen_msg_ids.add(norm_msg_id)
    return {
        "messageId": norm_msg_id,
        "subject": subject,
        "sender": sender,
        "receivedAt": (dt or datetime.now(timezone.utc)).isoformat(),
        "bodyText": body_text[:15000],
        "attachments": pdfs,
    }


def allowed_mailbox_roots() -> list[Path]:
    home = Path.home()
    roots = [
        home / "Downloads",
        home / "Documents",
        home / "Desktop",
        home / "AppData" / "Roaming" / "MailCraft",
        home / "AppData" / "Local" / "MailCraft",
        home / "Library" / "Application Support" / "MailCraft",
        home / ".local" / "share" / "mailcraft",
        home / ".local" / "share" / "MailCraft",
        home / ".config" / "mailcraft",
        home / "finance-vault",
    ]
    extra = os.environ.get("FINVAULT_MAILBOX_ROOTS", "").strip()
    if extra:
        for item in extra.split(os.pathsep):
            if item.strip():
                roots.append(Path(item.strip()).expanduser())
    return roots


def assert_allowed_mailbox_path(target: Path, allowed_roots: list[Path] | None = None) -> Path:
    resolved = target.expanduser().resolve()
    if os.environ.get("FINVAULT_ALLOW_CUSTOM_MAILBOX_PATHS", "").strip() == "1":
        return resolved
    roots = allowed_mailbox_roots() if allowed_roots is None else allowed_roots
    for root in roots:
        try:
            root_resolved = root.expanduser().resolve()
            if resolved == root_resolved or resolved.is_relative_to(root_resolved):
                return resolved
        except OSError:
            continue
    raise PermissionError(
        "Mailbox path is outside allowlisted folders (Downloads, Documents, Desktop, finance-vault, or MailCraft)."
    )


def _read_blob(blobs_dir: Path, sha_hex: Any) -> bytes | None:
    if not isinstance(sha_hex, str) or not _BLOB_SHA_RE.match(sha_hex.strip()):
        return None
    clean_sha = sha_hex.strip()
    root_resolved = blobs_dir.resolve()
    candidate = (root_resolved / clean_sha[:2] / clean_sha).resolve()
    if not candidate.is_relative_to(root_resolved):
        return None
    if candidate.is_file():
        try:
            if candidate.stat().st_size > MAX_ATTACHMENT_BYTES:
                return None
            return candidate.read_bytes()
        except OSError:
            return None
    return None


_PROGRESS: dict[str, Any] = {
    "active": False,
    "stage": "Idle",
    "messagesScanned": 0,
    "totalMessages": 0,
    "financeMatched": 0,
    "lastItem": "",
}


def get_extract_progress() -> dict[str, Any]:
    return dict(_PROGRESS)


def _set_progress(stage: str, scanned: int = 0, total: int = 0, matched: int = 0, last_item: str = "", active: bool = True) -> None:
    _PROGRESS["active"] = active
    _PROGRESS["stage"] = stage
    _PROGRESS["messagesScanned"] = scanned
    _PROGRESS["totalMessages"] = total
    _PROGRESS["financeMatched"] = matched
    _PROGRESS["lastItem"] = last_item


def _extract_from_mailcraft_index(
    path: Path, after_dt: datetime | None, max_messages: int
) -> dict[str, Any]:
    size_mb = round(path.stat().st_size / (1024 * 1024), 1)
    _set_progress(f"Reading MailCraft index ({size_mb} MB)...", 0, 0, 0, str(path))
    raw = path.read_bytes()
    if len(raw) < 24 or not raw.startswith(MAILCRAFT_INDEX_PREFIX):
        raise ValueError("Invalid MailCraft index header.")
    version = struct.unpack_from("<I", raw, 16)[0]
    if version < 3 or version > 10:
        raise ValueError(f"Unsupported MailCraft index format version: {version}")

    # Only include committed records; stage uncommitted deltas until kind=4 (COMMIT)
    committed_msgs: dict[int, tuple[dict[str, Any], dict[str, Any] | None]] = {}
    pending_puts: list[tuple[int, dict[str, Any], dict[str, Any] | None]] = []
    pending_deletes: list[int] = []

    off = 24
    total_len = len(raw)
    last_pct = -1
    try:
        while off + 21 <= total_len:
            rec_len = struct.unpack_from("<I", raw, off)[0]
            kind = raw[off + 4]
            if off + 5 + rec_len + 16 > total_len:
                break
            payload = raw[off + 5 : off + 5 + rec_len]
            off += 5 + rec_len + 16
            pct = min(100, int((off * 100) / total_len)) if total_len > 0 else 100
            if pct != last_pct:
                last_pct = pct
                _set_progress(
                    f"Reading MailCraft index ({pct}% · {size_mb} MB)",
                    len(committed_msgs),
                    0,
                    0,
                    f"{len(committed_msgs)} committed records",
                )

            if kind == 2 and len(payload) >= 13:
                coll = payload[0]
                if coll == 0:
                    item_id = struct.unpack_from("<Q", payload, 1)[0]
                    jlen = struct.unpack_from("<I", payload, 9)[0]
                    if 13 + jlen <= len(payload):
                        try:
                            msg_json = json.loads(payload[13 : 13 + jlen].decode("utf-8"))
                            blobs_raw = payload[13 + jlen :]
                            blobs_meta = json.loads(blobs_raw.decode("utf-8")) if blobs_raw else None
                        except Exception:
                            continue
                        pending_puts.append((item_id, msg_json, blobs_meta))
            elif kind == 3 and len(payload) >= 9:
                coll = payload[0]
                if coll == 0:
                    pending_deletes.append(struct.unpack_from("<Q", payload, 1)[0])
            elif kind == 4:
                for item_id, msg_json, blobs_meta in pending_puts:
                    committed_msgs[item_id] = (msg_json, blobs_meta)
                for item_id in pending_deletes:
                    committed_msgs.pop(item_id, None)
                pending_puts.clear()
                pending_deletes.clear()

        blobs_dir = path.parent / f"{path.name}.blobs"
        total_committed = min(len(committed_msgs), max_messages)
        scanned = 0
        matched: list[dict[str, Any]] = []
        for idx, (_, (msg_json, blobs_meta)) in enumerate(committed_msgs.items()):
            if scanned >= max_messages:
                break
            scanned += 1
            if scanned == 1 or scanned % 25 == 0 or scanned == total_committed:
                subj = str(msg_json.get("subject") or "").strip()[:120]
                _set_progress(
                    f"Scanning MailCraft emails ({scanned}/{total_committed})",
                    scanned,
                    total_committed,
                    len(matched),
                    subj,
                )
            rec = _normalize_mailcraft_message(
                msg_json, idx, path.stem, after_dt,
                blobs_dir=blobs_dir if blobs_dir.is_dir() else None,
                blobs_meta=blobs_meta,
            )
            if rec:
                matched.append(rec)

        return {
            "format": f"mailcraft_index_v{version}",
            "totalScanned": scanned,
            "matchedFinance": len(matched),
            "messages": matched,
        }
    finally:
        _set_progress("Idle", 0, 0, 0, "", active=False)


def _extract_from_mailcraft(
    path: Path, after_dt: datetime | None, max_messages: int
) -> dict[str, Any]:
    with path.open("rb") as fh:
        prefix = fh.read(32)
    if prefix.startswith(MAILCRAFT_INDEX_PREFIX):
        return _extract_from_mailcraft_index(path, after_dt, max_messages)

    with path.open("r", encoding="utf-8") as fh:
        data = json.load(fh)

    raw_messages = data.get("messages", [])
    if isinstance(raw_messages, dict):
        iter_messages = list(raw_messages.values())
    elif isinstance(raw_messages, list):
        iter_messages = raw_messages
    else:
        raise ValueError("Unrecognized .mailcraft JSON structure: expected a 'messages' object or list.")

    scanned = 0
    matched: list[dict[str, Any]] = []
    for idx, msg in enumerate(iter_messages):
        if scanned >= max_messages:
            break
        if not isinstance(msg, dict):
            continue
        scanned += 1
        rec = _normalize_mailcraft_message(msg, idx, path.stem, after_dt)
        if rec:
            matched.append(rec)

    return {
        "format": "mailcraft_json",
        "totalScanned": scanned,
        "matchedFinance": len(matched),
        "messages": matched,
    }


def _extract_mime_message(
    msg: email.message.Message, fallback_id: str, after_dt: datetime | None
) -> dict[str, Any] | None:
    dt = _parse_any_timestamp(msg.get("Date"))
    if after_dt and dt and dt < after_dt:
        return None

    subject = str(msg.get("Subject") or "").strip()
    sender = str(msg.get("From") or "").strip()
    msg_id = str(msg.get("Message-ID") or "").strip("<> \t\r\n") or fallback_id

    text_parts: list[str] = []
    html_parts: list[str] = []
    pdfs: list[dict[str, str]] = []

    if msg.is_multipart():
        for part in msg.walk():
            if part.is_multipart():
                continue
            ctype = (part.get_content_type() or "").lower()
            fname = part.get_filename() or ""
            payload = part.get_payload(decode=True) or b""
            if fname.lower().endswith(".pdf") or ctype == "application/pdf":
                if payload:
                    pdfs.append({
                        "fileName": fname or "statement.pdf",
                        "dataBase64": base64.b64encode(payload).decode("ascii"),
                    })
            elif ctype == "text/plain" and payload:
                charset = part.get_content_charset() or "utf-8"
                text_parts.append(payload.decode(charset, errors="replace"))
            elif ctype == "text/html" and payload:
                charset = part.get_content_charset() or "utf-8"
                html_parts.append(payload.decode(charset, errors="replace"))
    else:
        payload = msg.get_payload(decode=True) or b""
        charset = msg.get_content_charset() or "utf-8"
        ctype = (msg.get_content_type() or "").lower()
        decoded = payload.decode(charset, errors="replace")
        if ctype == "text/html":
            html_parts.append(decoded)
        else:
            text_parts.append(decoded)

    body_text = "\n".join(p.strip() for p in text_parts if p.strip()).strip()
    if not body_text and html_parts:
        body_text = _strip_html("\n".join(html_parts))

    if not _is_finance_candidate(subject, sender, body_text, pdfs):
        return None

    return {
        "messageId": _normalize_local_msg_id(msg_id),
        "subject": subject,
        "sender": sender,
        "receivedAt": (dt or datetime.now(timezone.utc)).isoformat(),
        "bodyText": body_text[:15000],
        "attachments": pdfs,
    }


def _extract_from_mbox(path: Path, after_dt: datetime | None, max_messages: int) -> dict[str, Any]:
    mbox = mailbox.mbox(str(path), factory=lambda f: email.message_from_binary_file(f, policy=policy.default), create=False)
    scanned = 0
    matched: list[dict[str, Any]] = []
    try:
        for idx, msg in enumerate(mbox):
            if scanned >= max_messages:
                break
            scanned += 1
            rec = _extract_mime_message(msg, f"mbox-{path.stem}-{idx}", after_dt)
            if rec:
                matched.append(rec)
    finally:
        mbox.close()

    return {
        "format": "mbox",
        "totalScanned": scanned,
        "matchedFinance": len(matched),
        "messages": matched,
    }


def _extract_from_eml_target(path: Path, after_dt: datetime | None, max_messages: int) -> dict[str, Any]:
    files = [path] if path.is_file() else sorted(path.rglob("*.eml"))
    scanned = 0
    matched: list[dict[str, Any]] = []
    for idx, eml_path in enumerate(files):
        if scanned >= max_messages:
            break
        scanned += 1
        with eml_path.open("rb") as fh:
            msg = email.message_from_binary_file(fh, policy=policy.default)
        rec = _extract_mime_message(msg, f"eml-{eml_path.stem}-{idx}", after_dt)
        if rec:
            matched.append(rec)

    return {
        "format": "eml",
        "totalScanned": scanned,
        "matchedFinance": len(matched),
        "messages": matched,
    }


_SESSION: dict[str, Any] = {
    "items": [],
    "blobsDir": None,
    "stem": "",
    "format": "",
    "afterDt": None,
    "seenPdfHashes": set(),
    "seenMsgIds": set(),
}


def close_mailbox_session() -> dict[str, Any]:
    _SESSION["items"] = []
    _SESSION["blobsDir"] = None
    _SESSION["stem"] = ""
    _SESSION["format"] = ""
    _SESSION["afterDt"] = None
    _SESSION["seenPdfHashes"] = set()
    _SESSION["seenMsgIds"] = set()
    _set_progress("Idle", 0, 0, 0, "", active=False)
    return {"closed": True}


def _parse_mailcraft_index_records(path: Path) -> tuple[int, list[tuple[dict[str, Any], dict[str, Any] | None]]]:
    size_mb = round(path.stat().st_size / (1024 * 1024), 1)
    _set_progress(f"Reading MailCraft index ({size_mb} MB)...", 0, 0, 0, str(path))
    raw = path.read_bytes()
    if len(raw) < 24 or not raw.startswith(MAILCRAFT_INDEX_PREFIX):
        raise ValueError("Invalid MailCraft index header.")
    version = struct.unpack_from("<I", raw, 16)[0]
    if version < 3 or version > 10:
        raise ValueError(f"Unsupported MailCraft index format version: {version}")

    committed_msgs: dict[int, tuple[dict[str, Any], dict[str, Any] | None]] = {}
    pending_puts: list[tuple[int, dict[str, Any], dict[str, Any] | None]] = []
    pending_deletes: list[int] = []

    off = 24
    total_len = len(raw)
    last_pct = -1
    while off + 21 <= total_len:
        rec_len = struct.unpack_from("<I", raw, off)[0]
        kind = raw[off + 4]
        if off + 5 + rec_len + 16 > total_len:
            break
        payload = raw[off + 5 : off + 5 + rec_len]
        off += 5 + rec_len + 16
        pct = min(100, int((off * 100) / total_len)) if total_len > 0 else 100
        if pct != last_pct:
            last_pct = pct
            _set_progress(
                f"Reading MailCraft index ({pct}% · {size_mb} MB)",
                len(committed_msgs),
                0,
                0,
                f"{len(committed_msgs)} emails indexed",
            )

        if kind == 2 and len(payload) >= 13 and payload[0] == 0:
            item_id = struct.unpack_from("<Q", payload, 1)[0]
            jlen = struct.unpack_from("<I", payload, 9)[0]
            if 13 + jlen <= len(payload):
                try:
                    msg_json = json.loads(payload[13 : 13 + jlen].decode("utf-8"))
                    blobs_raw = payload[13 + jlen :]
                    blobs_meta = json.loads(blobs_raw.decode("utf-8")) if blobs_raw else None
                except Exception:
                    continue
                pending_puts.append((item_id, msg_json, blobs_meta))
        elif kind == 3 and len(payload) >= 9 and payload[0] == 0:
            pending_deletes.append(struct.unpack_from("<Q", payload, 1)[0])
        elif kind == 4:
            for item_id, msg_json, blobs_meta in pending_puts:
                committed_msgs[item_id] = (msg_json, blobs_meta)
            for item_id in pending_deletes:
                committed_msgs.pop(item_id, None)
            pending_puts.clear()
            pending_deletes.clear()

    return version, list(committed_msgs.values())


def open_mailbox_session(
    source_path: Path,
    after_date: str | None = None,
    known_pdf_hashes: list[str] | None = None,
    known_msg_ids: list[str] | None = None,
) -> dict[str, Any]:
    source_path = assert_allowed_mailbox_path(source_path)
    if not source_path.exists():
        raise FileNotFoundError(f"Mailbox path not found: {source_path}")
    close_mailbox_session()
    after_dt = _parse_after_date(after_date)
    if source_path.suffix.lower() != ".mailcraft":
        res = extract_local_mailbox(source_path, after_date, 200000)
        return {
            "mode": "direct",
            "format": res.get("format", "local"),
            "totalMessages": res.get("totalScanned", len(res.get("messages", []))),
            "messages": res.get("messages", []),
        }

    with source_path.open("rb") as fh:
        prefix = fh.read(32)
    if not prefix.startswith(MAILCRAFT_INDEX_PREFIX):
        res = extract_local_mailbox(source_path, after_date, 200000)
        return {
            "mode": "direct",
            "format": res.get("format", "mailcraft_json"),
            "totalMessages": res.get("totalScanned", len(res.get("messages", []))),
            "messages": res.get("messages", []),
        }

    try:
        version, items = _parse_mailcraft_index_records(source_path)
    finally:
        _set_progress("Index ready", len(_SESSION["items"]), 0, 0, "", active=False)

    blobs_dir = source_path.parent / f"{source_path.name}.blobs"
    _SESSION["items"] = items
    _SESSION["blobsDir"] = blobs_dir if blobs_dir.is_dir() else None
    _SESSION["stem"] = source_path.stem
    _SESSION["format"] = f"mailcraft_index_v{version}"
    _SESSION["afterDt"] = after_dt
    _SESSION["seenPdfHashes"] = {h.lower() for h in (known_pdf_hashes or []) if h}
    _SESSION["seenMsgIds"] = {m for m in (known_msg_ids or []) if m}
    return {
        "mode": "batched",
        "format": _SESSION["format"],
        "totalMessages": len(items),
    }


def read_mailbox_batch(offset: int = 0, limit: int = 1) -> dict[str, Any]:
    items = _SESSION["items"]
    total = len(items)
    start = max(0, int(offset))
    end = min(total, start + max(1, min(int(limit), 1000)))
    blobs_dir = _SESSION["blobsDir"]
    stem = _SESSION["stem"]
    after_dt = _SESSION["afterDt"]
    seen_pdf_hashes: set[str] = _SESSION["seenPdfHashes"]
    seen_msg_ids: set[str] = _SESSION["seenMsgIds"]

    def _work(idx: int) -> dict[str, Any] | None:
        msg_json, blobs_meta = items[idx]
        return _normalize_mailcraft_message(
            msg_json, idx, stem, after_dt,
            blobs_dir=blobs_dir,
            blobs_meta=blobs_meta,
            seen_pdf_hashes=seen_pdf_hashes,
            seen_msg_ids=seen_msg_ids,
        )

    if end - start == 1:
        results = [_work(start)] if start < total else []
    else:
        with ThreadPoolExecutor(max_workers=4) as pool:
            results = list(pool.map(_work, range(start, end)))

    matched = [r for r in results if r is not None]
    progress_pct = min(100, int((end * 100) / total)) if total > 0 else 100
    return {
        "format": _SESSION["format"],
        "offset": start,
        "nextOffset": end,
        "totalMessages": total,
        "progressPct": progress_pct,
        "scannedInBatch": end - start,
        "done": end >= total,
        "messages": matched,
    }


def extract_local_mailbox(
    source_path: Path,
    after_date: str | None = None,
    max_messages: int = 2000,
    allowed_roots: list[Path] | None = None,
) -> dict[str, Any]:
    source_path = assert_allowed_mailbox_path(source_path, allowed_roots=allowed_roots)
    if not source_path.exists():
        raise FileNotFoundError(f"Mailbox path not found: {source_path}")

    after_dt = _parse_after_date(after_date)
    bounded_max = max(1, min(int(max_messages or 2000), 200000))

    if source_path.is_dir():
        return _extract_from_eml_target(source_path, after_dt, bounded_max)

    suffix = source_path.suffix.lower()
    if suffix == ".mailcraft":
        return _extract_from_mailcraft(source_path, after_dt, bounded_max)
    if suffix == ".mbox":
        return _extract_from_mbox(source_path, after_dt, bounded_max)
    if suffix == ".eml":
        return _extract_from_eml_target(source_path, after_dt, bounded_max)

    raise ValueError(
        f"Unsupported mailbox file '{source_path.name}'. Provide a self-contained .mailcraft file, "
        ".mbox archive, .eml file, or folder of .eml files."
    )


def discover_local_mailboxes() -> list[dict[str, Any]]:
    home = Path.home()
    roots = [
        home / "Downloads",
        home / "Documents",
        home / "Desktop",
        home / "AppData" / "Roaming" / "MailCraft",
        home / "AppData" / "Local" / "MailCraft",
        home / "Library" / "Application Support" / "MailCraft",
        home / ".local" / "share" / "mailcraft",
        home / ".local" / "share" / "MailCraft",
        home / ".config" / "mailcraft",
        home / "finance-vault",
    ]
    mb_dir = home / "finance-vault" / "mailboxes"
    if mb_dir.exists() and mb_dir.is_dir():
        for sub in mb_dir.iterdir():
            if sub.is_dir():
                roots.append(sub)
    candidates: list[dict[str, Any]] = []
    seen: set[str] = set()

    for root in roots:
        if not root.exists() or not root.is_dir():
            continue
        try:
            entries = list(root.iterdir())
        except OSError:
            continue

        eml_count = sum(1 for p in entries if p.is_file() and p.suffix.lower() == ".eml")
        if eml_count > 0:
            key = str(root.resolve())
            if key not in seen:
                seen.add(key)
                candidates.append({
                    "path": key,
                    "kind": "eml_folder",
                    "name": f"{root.name} ({eml_count} .eml files)",
                    "importable": True,
                    "note": "Ready to import",
                })

        for entry in entries:
            if not entry.is_file():
                continue
            ext = entry.suffix.lower()
            if ext not in (".mailcraft", ".mbox", ".eml"):
                continue
            key = str(entry.resolve())
            if key in seen:
                continue
            seen.add(key)
            importable = True
            note = "Ready to import"
            kind = ext.lstrip(".")
            if ext == ".mailcraft":
                try:
                    with entry.open("rb") as fh:
                        head = fh.read(16)
                    if head.startswith(MAILCRAFT_INDEX_PREFIX):
                        note = "Live MailCraft working mailbox (index + blobs) — ready to import"
                except OSError:
                    importable = False
                    note = "Unreadable"
            candidates.append({
                "path": key,
                "kind": kind,
                "name": entry.name,
                "importable": importable,
                "note": note,
            })

    return candidates
