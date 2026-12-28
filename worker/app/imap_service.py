from __future__ import annotations

import email
from email import policy
import imaplib
import ipaddress
import os
import re
import socket
import ssl
from datetime import date, datetime, timezone
from typing import Any, Callable, Dict, List, Optional, Tuple

from app.mailbox_service import (
    FINANCE_KEYWORDS,
    _extract_mime_message,
    _parse_after_date,
)

# Common IMAP provider presets (no Google Cloud project or MailCraft app needed)
IMAP_PRESETS: Dict[str, Dict[str, Any]] = {
    "gmail.com": {"provider": "Gmail", "host": "imap.gmail.com", "port": 993, "note": "Use a 16-char Google App Password (requires 2FA)."},
    "googlemail.com": {"provider": "Gmail", "host": "imap.gmail.com", "port": 993, "note": "Use a 16-char Google App Password (requires 2FA)."},
    "yahoo.com": {"provider": "Yahoo Mail", "host": "imap.mail.yahoo.com", "port": 993, "note": "Use a Yahoo App Password."},
    "yahoo.co.in": {"provider": "Yahoo Mail", "host": "imap.mail.yahoo.com", "port": 993, "note": "Use a Yahoo App Password."},
    "icloud.com": {"provider": "iCloud Mail", "host": "imap.mail.me.com", "port": 993, "note": "Use an Apple app-specific password."},
    "me.com": {"provider": "iCloud Mail", "host": "imap.mail.me.com", "port": 993, "note": "Use an Apple app-specific password."},
    "zoho.com": {"provider": "Zoho Mail", "host": "imap.zoho.com", "port": 993, "note": "Enable IMAP access & use an App Password."},
    "zoho.in": {"provider": "Zoho Mail", "host": "imap.zoho.in", "port": 993, "note": "Enable IMAP access & use an App Password."},
    "fastmail.com": {"provider": "Fastmail", "host": "imap.fastmail.com", "port": 993, "note": "Use a Fastmail App Password."},
    "outlook.com": {"provider": "Outlook / Microsoft 365", "host": "outlook.office365.com", "port": 993, "note": "Microsoft 365 may require OAuth2 (XOAUTH2) instead of app passwords."},
    "hotmail.com": {"provider": "Outlook / Microsoft 365", "host": "outlook.office365.com", "port": 993, "note": "Microsoft 365 may require OAuth2 (XOAUTH2) instead of app passwords."},
}

HEADER_FINANCE_EXTRA = (
    "hdfc", "icici", "sbi", "axis", "kotak", "hsbc", "idfc", "indusind",
    "scapia", "federal", "sbm", "aubank", "au bank", "cdsl", "nsdl", "cas",
    "statement", "credit card", "e-account", "debited", "credited", "upi",
    "transaction", "bill", "experian", "cibil", "mutual fund", "folio", "payment",
)

UID_RE = re.compile(r"^\d+$")
UIDVALIDITY_RE = re.compile(r"UIDVALIDITY\s+(\d+)", re.IGNORECASE)
UID_HEADER_RE = re.compile(rb"UID\s+(\d+)")
IMAP_MONTHS = ("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")


def list_provider_presets() -> List[Dict[str, Any]]:
    seen = set()
    out = []
    for info in IMAP_PRESETS.values():
        key = (info["provider"], info["host"])
        if key in seen:
            continue
        seen.add(key)
        out.append(dict(info))
    return out


def detect_imap_settings(email_address: str, host: Optional[str] = None, port: Optional[int] = None) -> Dict[str, Any]:
    addr = (email_address or "").strip().lower()
    domain = addr.split("@", 1)[1] if "@" in addr else ""
    preset = IMAP_PRESETS.get(domain)
    resolved_host = (host or "").strip() or (preset["host"] if preset else "")
    resolved_port = int(port or (preset["port"] if preset else 993))
    if not resolved_host:
        raise ValueError("Unable to auto-detect IMAP host. Please provide the IMAP server hostname.")
    if resolved_port < 1 or resolved_port > 65535:
        raise ValueError("IMAP port must be between 1 and 65535.")
    return {
        "provider": preset["provider"] if preset else "Custom IMAP",
        "host": resolved_host,
        "port": resolved_port,
        "note": preset["note"] if preset else "Ensure TLS/SSL (port 993) and use an App Password.",
    }


def _validate_imap_host_ssrf(host: str) -> None:
    """Blocks SSRF targeting loopback/link-local/private IPs when deployed on a server."""
    if os.environ.get("FINVAULT_ALLOW_PRIVATE_IMAP", "").strip() == "1":
        return
    clean = host.strip().lower()
    if clean in ("localhost", "127.0.0.1", "::1"):
        raise PermissionError("Loopback IMAP hosts are blocked for security.")
    try:
        infos = socket.getaddrinfo(clean, None, proto=socket.IPPROTO_TCP)
    except socket.gaierror as exc:
        raise ValueError(f"Unable to resolve IMAP host '{clean}'.") from exc
    for info in infos:
        ip_str = info[4][0]
        try:
            ip = ipaddress.ip_address(ip_str)
            if ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_reserved or ip.is_multicast:
                raise PermissionError(f"Private/internal IMAP address '{ip_str}' is blocked.")
        except ValueError:
            continue


def _build_tls_context() -> ssl.SSLContext:
    ctx = ssl.create_default_context()
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    return ctx


def _format_imap_date(after_date: Optional[str]) -> Optional[str]:
    if not after_date or not after_date.strip():
        return None
    d = date.fromisoformat(after_date.strip())
    return f"{d.day:02d}-{IMAP_MONTHS[d.month - 1]}-{d.year}"


def build_xoauth2_bytes(email_address: str, access_token: str) -> bytes:
    """Constructs the RFC 6749 / Google / Microsoft IMAP SASL XOAUTH2 initial response."""
    clean_email = (email_address or "").strip()
    clean_token = (access_token or "").strip()
    if not clean_email or not clean_token:
        raise ValueError("Email address and OAuth2 access token are required for XOAUTH2.")
    for ch in ("\x01", "\r", "\n", "\x00"):
        if ch in clean_email or ch in clean_token:
            raise ValueError("Invalid control character in XOAUTH2 credentials.")
    return f"user={clean_email}\x01auth=Bearer {clean_token}\x01\x01".encode("utf-8")


def _open_readonly_imap(
    host: str,
    port: int,
    email_address: str,
    password: str,
    folder: str,
    oauth_access_token: Optional[str] = None,
    connector: Optional[Callable[[str, int, ssl.SSLContext], Any]] = None,
) -> Tuple[Any, Optional[int]]:
    if connector is None:
        _validate_imap_host_ssrf(host)
        ctx = _build_tls_context()
        conn = imaplib.IMAP4_SSL(host, port, ssl_context=ctx, timeout=20)
    else:
        conn = connector(host, port, _build_tls_context())

    if oauth_access_token and oauth_access_token.strip():
        xoauth2_payload = build_xoauth2_bytes(email_address, oauth_access_token)
        # imaplib handles Base64 encoding of the callback return value for AUTHENTICATE XOAUTH2
        conn.authenticate("XOAUTH2", lambda _challenge: xoauth2_payload)
    else:
        effective_password = (
            password.replace(" ", "").strip()
            if host.strip().lower() in ("imap.gmail.com", "imap.googlemail.com")
            else password
        )
        conn.login(email_address, effective_password)
    raw_folder = (folder or "INBOX").strip()
    if any(ch in raw_folder for ch in ("\r", "\n", "\x00")):
        raise ValueError("Invalid mailbox folder name.")
    if " " in raw_folder and not (raw_folder.startswith('"') and raw_folder.endswith('"')):
        escaped = raw_folder.replace("\\", "\\\\").replace('"', '\\"')
        select_target = f'"{escaped}"'
    else:
        select_target = raw_folder
    status, data = conn.select(select_target, readonly=True)  # IMAP EXAMINE — strictly read-only!
    if status != "OK":
        conn.logout()
        raise ValueError(f"Unable to open folder '{raw_folder}' in read-only mode.")

    uid_validity = None
    resp_val = conn.response("UIDVALIDITY")
    if resp_val and resp_val[1] and resp_val[1][0]:
        raw_val = resp_val[1][0]
        if isinstance(raw_val, bytes):
            raw_val = raw_val.decode("ascii", errors="ignore")
        if raw_val.strip().isdigit():
            uid_validity = int(raw_val.strip())
    if uid_validity is None and data:
        for item in data:
            if isinstance(item, bytes):
                m = UIDVALIDITY_RE.search(item.decode("ascii", errors="ignore"))
                if m:
                    uid_validity = int(m.group(1))
                    break
    return conn, uid_validity


def test_imap_connection(
    email_address: str,
    password: str = "",
    host: Optional[str] = None,
    port: Optional[int] = None,
    folder: str = "INBOX",
    oauth_access_token: Optional[str] = None,
    connector: Optional[Callable[[str, int, ssl.SSLContext], Any]] = None,
) -> Dict[str, Any]:
    cfg = detect_imap_settings(email_address, host, port)
    auth_method = "XOAUTH2" if (oauth_access_token and oauth_access_token.strip()) else "APP_PASSWORD"
    conn = None
    try:
        conn, uid_validity = _open_readonly_imap(
            cfg["host"],
            cfg["port"],
            email_address.strip(),
            password,
            folder,
            oauth_access_token=oauth_access_token,
            connector=connector,
        )
        return {
            "ok": True,
            "provider": cfg["provider"],
            "host": cfg["host"],
            "port": cfg["port"],
            "folder": folder,
            "authMethod": auth_method,
            "readOnly": True,
            "uidValidity": uid_validity,
        }
    finally:
        if conn is not None:
            try:
                conn.logout()
            except Exception:
                pass


def _header_looks_finance(subject: str, sender: str) -> bool:
    haystack = f"{sender}\n{subject}".lower()
    if any(kw in haystack for kw in HEADER_FINANCE_EXTRA):
        return True
    return any(kw in haystack for kw in FINANCE_KEYWORDS)


def stream_sync_imap(
    email_address: str,
    password: str = "",
    host: Optional[str] = None,
    port: Optional[int] = None,
    folder: str = "INBOX",
    after_date: Optional[str] = None,
    last_uid: int = 0,
    expected_uid_validity: Optional[int] = None,
    max_messages: int = 500,
    include_bodies: bool = True,
    oauth_access_token: Optional[str] = None,
    connector: Optional[Callable[[str, int, ssl.SSLContext], Any]] = None,
) -> Dict[str, Any]:
    """
    Connects via read-only IMAP/TLS (EXAMINE) using either XOAUTH2 (passwordless browser OAuth2)
    or an App Password, inspects headers first, skips non-finance mail on the server, and
    streams only matching finance messages & PDF attachments in memory.
    """
    cfg = detect_imap_settings(email_address, host, port)
    auth_method = "XOAUTH2" if (oauth_access_token and oauth_access_token.strip()) else "APP_PASSWORD"
    bounded_max = max(1, min(int(max_messages or 500), 2000))
    after_dt = _parse_after_date(after_date)
    imap_since = _format_imap_date(after_date)

    conn = None
    try:
        conn, uid_validity = _open_readonly_imap(
            cfg["host"],
            cfg["port"],
            email_address.strip(),
            password,
            folder,
            oauth_access_token=oauth_access_token,
            connector=connector,
        )

        # Reset incremental cursor safely if mailbox UIDVALIDITY rotated
        effective_last_uid = int(last_uid or 0)
        uid_validity_reset = False
        if expected_uid_validity is not None and uid_validity is not None and int(expected_uid_validity) != uid_validity:
            effective_last_uid = 0
            uid_validity_reset = True

        criteria: List[str] = []
        if effective_last_uid > 0:
            criteria.append(f"UID {effective_last_uid + 1}:*")
        elif imap_since:
            criteria.append(f"SINCE {imap_since}")
        else:
            criteria.append("ALL")

        search_status, search_data = conn.uid("search", None, *criteria)
        if search_status != "OK" or not search_data or not search_data[0]:
            return {
                "format": "imap_stream",
                "provider": cfg["provider"],
                "host": cfg["host"],
                "folder": folder,
                "authMethod": auth_method,
                "readOnly": True,
                "uidValidity": uid_validity,
                "uidValidityReset": uid_validity_reset,
                "lastUid": effective_last_uid,
                "headersScanned": 0,
                "skippedNonFinance": 0,
                "matchedFinance": 0,
                "messages": [],
            }

        raw_uids = search_data[0].decode("ascii", errors="ignore").split()
        uids = [int(u) for u in raw_uids if UID_RE.match(u) and int(u) > effective_last_uid]
        uids.sort()
        if len(uids) > bounded_max:
            # Process most recent messages first so inbox backfill gets current data quickly
            uids = uids[-bounded_max:]

        headers_scanned = 0
        skipped_non_finance = 0
        highest_uid = effective_last_uid
        matched_messages: List[Dict[str, Any]] = []

        for uid in uids:
            if uid > highest_uid:
                highest_uid = uid
            headers_scanned += 1

            # Step 1: Peek ONLY minimal headers — promotions/media never download!
            hdr_status, hdr_data = conn.uid(
                "fetch", str(uid), "(BODY.PEEK[HEADER.FIELDS (FROM SUBJECT DATE MESSAGE-ID)])"
            )
            if hdr_status != "OK" or not hdr_data:
                continue
            hdr_bytes = b""
            for part in hdr_data:
                if isinstance(part, tuple) and len(part) >= 2 and isinstance(part[1], (bytes, bytearray)):
                    hdr_bytes = bytes(part[1])
                    break
            if not hdr_bytes:
                continue

            hdr_msg = email.message_from_bytes(hdr_bytes, policy=policy.default)
            subject = str(hdr_msg.get("Subject") or "").strip()
            sender = str(hdr_msg.get("From") or "").strip()

            if not _header_looks_finance(subject, sender):
                skipped_non_finance += 1
                continue

            # Step 2: Only for matching finance emails, peek full RFC822 message into RAM (read-only!)
            full_status, full_data = conn.uid("fetch", str(uid), "(BODY.PEEK[])")
            if full_status != "OK" or not full_data:
                continue
            raw_rfc822 = b""
            for part in full_data:
                if isinstance(part, tuple) and len(part) >= 2 and isinstance(part[1], (bytes, bytearray)):
                    raw_rfc822 = bytes(part[1])
                    break
            if not raw_rfc822:
                continue

            mime_msg = email.message_from_bytes(raw_rfc822, policy=policy.default)
            rec = _extract_mime_message(mime_msg, f"imap-{uid}", after_dt)
            if not rec:
                skipped_non_finance += 1
                continue
            if not include_bodies and not rec.get("attachments"):
                continue
            rec["imapUid"] = uid
            matched_messages.append(rec)

        return {
            "format": "imap_stream",
            "provider": cfg["provider"],
            "host": cfg["host"],
            "folder": folder,
            "authMethod": auth_method,
            "readOnly": True,
            "uidValidity": uid_validity,
            "uidValidityReset": uid_validity_reset,
            "lastUid": highest_uid,
            "headersScanned": headers_scanned,
            "skippedNonFinance": skipped_non_finance,
            "matchedFinance": len(matched_messages),
            "messages": matched_messages,
        }
    finally:
        if conn is not None:
            try:
                conn.logout()
            except Exception:
                pass
