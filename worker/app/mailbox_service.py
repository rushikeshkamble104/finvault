from __future__ import annotations

import base64
import email
from email import policy
from email.utils import parsedate_to_datetime
import hashlib
import html
import json
import mailbox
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
    "scapia",
    "federal bank",
    "sbm",
    "au bank",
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
    "bill",
    "payment advice",
    "inr",
    "rs.",
    "₹",
)

MAILCRAFT_INDEX_PREFIX = b"MailCraft index\n"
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
def _is_finance_candidate(subject: str, sender: str, body_text: str, pdfs: list[dict[str, str]]) -> bool:
    if pdfs:
        return True
    haystack = f"{sender}\n{subject}\n{body_text[:2500]}".lower()
    return any(kw in haystack for kw in FINANCE_KEYWORDS)


def _format_address(addr: Any) -> str:
    if isinstance(addr, dict):
        name = str(addr.get("name") or "").strip()
        email_addr = str(addr.get("address") or addr.get("email") or "").strip()
        if name and email_addr:
            return f"{name} <{email_addr}>"
        return email_addr or name
    return str(addr or "").strip()


def _normalize_mailcraft_message(
    msg: dict[str, Any],
    idx: int,
    stem: str,
    after_dt: datetime | None,
    blobs_dir: Path | None = None,
    blobs_meta: dict[str, Any] | None = None,
) -> dict[str, Any] | None:
    dt = _parse_any_timestamp(msg.get("received") or msg.get("date"))
    if after_dt and dt and dt < after_dt:
        return None

    subject = str(msg.get("subject") or "").strip()
    sender = _format_address(msg.get("from"))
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
    for att_idx, att in enumerate(msg.get("attachments") or []):
        if not isinstance(att, dict):
            continue
        fname = str(att.get("name") or att.get("filename") or "attachment.pdf").strip()
        mime = str(att.get("mime") or "").lower()
        if not (fname.lower().endswith(".pdf") or mime == "application/pdf"):
            continue
        raw_b64 = att.get("data")
        b64_str = ""
        if isinstance(raw_b64, list) and raw_b64:
            b64_str = base64.b64encode(bytes(raw_b64)).decode("ascii")
        elif isinstance(raw_b64, str) and raw_b64.strip():
            b64_str = raw_b64.strip()
        elif blobs_dir and att_idx < len(blob_atts) and isinstance(blob_atts[att_idx], list) and blob_atts[att_idx]:
            blob_bytes = _read_blob(blobs_dir, blob_atts[att_idx][0])
            if blob_bytes:
                b64_str = base64.b64encode(blob_bytes).decode("ascii")
        if b64_str:
            pdfs.append({"fileName": fname, "dataBase64": b64_str})

    if not _is_finance_candidate(subject, sender, body_text, pdfs):
        return None

    msg_id = str(msg.get("messageId") or msg.get("message_id") or f"mc-{stem}-{msg.get('id', idx)}")
    return {
        "messageId": _normalize_local_msg_id(msg_id),
        "subject": subject,
        "sender": sender,
        "receivedAt": (dt or datetime.now(timezone.utc)).isoformat(),
        "bodyText": body_text[:15000],
        "attachments": pdfs,
    }


def _read_blob(blobs_dir: Path, sha_hex: Any) -> bytes | None:
    if not isinstance(sha_hex, str) or len(sha_hex) < 4:
        return None
    candidate = blobs_dir / sha_hex[:2] / sha_hex
    if candidate.is_file():
        try:
            return candidate.read_bytes()
        except OSError:
            return None
    return None


def _extract_from_mailcraft_index(
    path: Path, after_dt: datetime | None, max_messages: int
) -> dict[str, Any]:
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
    while off + 21 <= total_len:
        rec_len = struct.unpack_from("<I", raw, off)[0]
        kind = raw[off + 4]
        if off + 5 + rec_len + 16 > total_len:
            break
        payload = raw[off + 5 : off + 5 + rec_len]
        off += 5 + rec_len + 16

        if kind == 2 and len(payload) >= 13:
            coll = payload[0]
            if coll == 0:
                item_id = struct.unpack_from("<Q", payload, 1)[0]
                jlen = struct.unpack_from("<I", payload, 9)[0]
                if 13 + jlen <= len(payload):
                    msg_json = json.loads(payload[13 : 13 + jlen].decode("utf-8"))
                    blobs_raw = payload[13 + jlen :]
                    blobs_meta = json.loads(blobs_raw.decode("utf-8")) if blobs_raw else None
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
    scanned = 0
    matched: list[dict[str, Any]] = []
    for idx, (_, (msg_json, blobs_meta)) in enumerate(committed_msgs.items()):
        if scanned >= max_messages:
            break
        scanned += 1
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


def extract_local_mailbox(
    source_path: Path,
    after_date: str | None = None,
    max_messages: int = 2000,
) -> dict[str, Any]:
    if not source_path.exists():
        raise FileNotFoundError(f"Mailbox path not found: {source_path}")

    after_dt = _parse_after_date(after_date)
    bounded_max = max(1, min(int(max_messages or 2000), 10000))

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
        home / "finance-vault",
    ]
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
