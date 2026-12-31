from __future__ import annotations

import email.utils
from email.message import EmailMessage
import json
import os
from pathlib import Path
import shutil
import smtplib
import ssl
import subprocess
import tempfile
from typing import Any, Optional


def find_mailcraft_cli() -> Optional[str]:
    cli = shutil.which("mailcraft-cli")
    if cli:
        return cli
    local_cli = Path.home() / ".local" / "bin" / "mailcraft-cli"
    if local_cli.is_file():
        return str(local_cli)
    return None


def is_mailcraft_app_running() -> bool:
    try:
        if os.name == "nt":
            proc = subprocess.run(
                ["tasklist", "/FI", "IMAGENAME eq MailCraft.exe"],
                capture_output=True, text=True, timeout=5, check=False,
            )
            return "mailcraft.exe" in (proc.stdout or "").lower()
        proc = subprocess.run(
            ["pgrep", "-x", "MailCraft"],
            capture_output=True, text=True, timeout=5, check=False,
        )
        if proc.returncode == 0:
            return True
        proc2 = subprocess.run(
            ["pgrep", "-x", "mailcraft"],
            capture_output=True, text=True, timeout=5, check=False,
        )
        return proc2.returncode == 0
    except Exception:
        return False


MAX_ATTACH_BYTES = 20 * 1024 * 1024
MAX_TOTAL_ATTACH_BYTES = 25 * 1024 * 1024


def _validate_attachments(attachments: Optional[list[dict[str, Any]]]) -> list[tuple[Path, str]]:
    if not attachments:
        return []
    out: list[tuple[Path, str]] = []
    total = 0
    for item in attachments:
        raw_path = str(item.get("path") or "").strip()
        if not raw_path:
            continue
        p = Path(raw_path).resolve()
        if not p.is_file():
            continue
        size = p.stat().st_size
        if size <= 0 or size > MAX_ATTACH_BYTES:
            raise ValueError(f"Attachment {p.name} exceeds the 20 MB per-file limit.")
        total += size
        if total > MAX_TOTAL_ATTACH_BYTES:
            raise ValueError("Combined PDF attachments exceed the 25 MB email limit.")
        name = _clean_header(str(item.get("filename") or p.name)) or p.name
        out.append((p, name))
    return out


def send_self_mail_via_mailcraft(
    mailbox_path: str,
    from_email: str,
    to_email: str,
    subject: str,
    body_text: str,
    sync_timeout_seconds: int = 45,
    attachments: Optional[list[dict[str, Any]]] = None,
) -> dict[str, Any]:
    cli = find_mailcraft_cli()
    if not cli:
        return {
            "sent": False,
            "channel": "MAILCRAFT_MISSING",
            "needsCliInstall": True,
            "message": "Install MailCraft CLI once (no App Password needed) to send updates via MailCraft.",
        }
    if not mailbox_path or not Path(mailbox_path).exists():
        return {
            "sent": False,
            "channel": "MAILCRAFT_NO_MAILBOX",
            "message": "Open MailCraft and sign in with your email account first.",
        }
    if is_mailcraft_app_running():
        return {
            "sent": False,
            "channel": "MAILCRAFT_OPEN",
            "mailcraftOpen": True,
            "message": "MailCraft is currently open and using your mailbox. Close MailCraft, then click Self-Mail again to queue & send via MailCraft (no App Password needed).",
        }

    sender = _clean_header(from_email)
    recipient = _clean_header(to_email or sender)
    subj = _clean_header(subject)
    if not recipient or "@" not in recipient:
        raise ValueError("Valid recipient email address is required.")

    # Discover matching account ID in the MailCraft mailbox
    account_id: Optional[int] = None
    account_email = sender or recipient
    info_proc = subprocess.run(
        [cli, "info", mailbox_path],
        capture_output=True, text=True, timeout=20, check=False,
    )
    if info_proc.returncode == 0 and info_proc.stdout.strip():
        try:
            info = json.loads(info_proc.stdout)
            accounts = info.get("accounts") or []
            for acct in accounts:
                ae = str(acct.get("email") or "").strip().lower()
                if ae and (ae == recipient.lower() or ae == sender.lower()):
                    account_id = acct.get("id")
                    account_email = str(acct.get("email"))
                    break
            if account_id is None and accounts:
                account_id = accounts[0].get("id")
                account_email = str(accounts[0].get("email") or account_email)
        except Exception:
            pass

    valid_attachments = _validate_attachments(attachments)
    new_payload: dict[str, Any] = {
        "to": recipient,
        "subject": subj,
        "body": body_text or "",
    }
    if account_id is not None:
        new_payload["account"] = account_id
    if account_email and "@" in account_email:
        new_payload["from"] = account_email

    cmd_args = [
        cli, "run",
        "--file", mailbox_path,
        "--cmd", f"mail.new={json.dumps(new_payload)}",
    ]
    for att_path, _att_name in valid_attachments:
        cmd_args.extend(["--cmd", f"compose.attach={json.dumps({'path': str(att_path)})}"])
    cmd_args.extend([
        "--cmd", 'compose.send={"confirmed":true}',
        "--save", mailbox_path,
    ])

    run_proc = subprocess.run(
        cmd_args,
        capture_output=True, text=True, timeout=60, check=False,
    )
    if run_proc.returncode != 0:
        err = (run_proc.stderr or run_proc.stdout or f"exit {run_proc.returncode}").strip()[:280]
        return {
            "sent": False,
            "channel": "MAILCRAFT_ERROR",
            "error": err,
            "message": f"MailCraft could not queue the message: {err}",
        }

    # Try immediate delivery via MailCraft's official sync command (no App Password passed)
    sync_proc = subprocess.run(
        [cli, "sync", mailbox_path, "--account", account_email],
        capture_output=True, text=True, timeout=sync_timeout_seconds, check=False,
    )
    sync_out = ((sync_proc.stdout or "") + "\n" + (sync_proc.stderr or "")).strip()
    needs_signin = any(
        k in sync_out.lower()
        for k in ("mailcraft_password", "mailcraft_access_token", "open in", "sign in", "https://accounts.google.com", "https://login.microsoftonline.com")
    )
    if sync_proc.returncode == 0 and not needs_signin:
        att_note = f" with {len(valid_attachments)} PDF attachment(s)" if valid_attachments else ""
        return {
            "sent": True,
            "channel": "MAILCRAFT",
            "recipient": recipient,
            "attachmentCount": len(valid_attachments),
            "message": f"Sent{att_note} to {recipient} via MailCraft.",
        }

    # Queued safely in MailCraft Outbox — opening MailCraft delivers it using its saved sign-in
    att_note = f" ({len(valid_attachments)} unlocked PDF(s) attached)" if valid_attachments else ""
    return {
        "sent": False,
        "queued": True,
        "channel": "MAILCRAFT_QUEUED",
        "recipient": recipient,
        "attachmentCount": len(valid_attachments),
        "message": f"Queued in MailCraft Outbox{att_note}. Open MailCraft and press Send/Receive — it sends using your existing MailCraft sign-in (no App Password needed).",
    }


def _clean_header(value: str) -> str:
    return (value or "").replace("\r", " ").replace("\n", " ").strip()


def _validate_port(port: int) -> int:
    p = int(port)
    if p < 1 or p > 65535:
        raise ValueError("Invalid SMTP port.")
    return p


def build_self_update_eml(
    sender_email: str,
    recipient_email: str,
    subject: str,
    body_text: str,
    attachments: Optional[list[dict[str, Any]]] = None,
) -> bytes:
    msg = EmailMessage()
    msg["From"] = _clean_header(sender_email)
    msg["To"] = _clean_header(recipient_email)
    msg["Subject"] = _clean_header(subject)
    msg["Date"] = email.utils.formatdate(localtime=True)
    msg["X-FinVault-Self-Update"] = "1"
    msg.set_content(body_text or "")
    for att_path, att_name in _validate_attachments(attachments):
        msg.add_attachment(
            att_path.read_bytes(),
            maintype="application",
            subtype="pdf",
            filename=att_name,
        )
    return msg.as_bytes()


def send_self_mail_smtp(
    smtp_host: str,
    smtp_port: int,
    smtp_user: str,
    smtp_password: str,
    from_email: str,
    to_email: str,
    subject: str,
    body_text: str,
    use_ssl: Optional[bool] = None,
    timeout_seconds: int = 30,
    attachments: Optional[list[dict[str, Any]]] = None,
) -> dict[str, Any]:
    host = _clean_header(smtp_host)
    if not host or any(ch.isspace() for ch in host):
        raise ValueError("Valid SMTP host is required.")
    port = _validate_port(smtp_port)
    user = _clean_header(smtp_user)
    sender = _clean_header(from_email or smtp_user)
    recipient = _clean_header(to_email or sender)
    subj = _clean_header(subject)

    if not sender or "@" not in sender or not recipient or "@" not in recipient:
        raise ValueError("Valid sender and recipient email addresses are required.")
    if not user or not smtp_password:
        raise ValueError("SMTP username and app password are required.")

    valid_attachments = _validate_attachments(attachments)
    raw_bytes = build_self_update_eml(sender, recipient, subj, body_text, attachments=attachments)
    implicit_ssl = use_ssl if use_ssl is not None else (port == 465)
    tls_ctx = ssl.create_default_context()

    if implicit_ssl:
        with smtplib.SMTP_SSL(host, port, timeout=timeout_seconds, context=tls_ctx) as server:
            server.ehlo()
            server.login(user, smtp_password)
            server.sendmail(sender, [recipient], raw_bytes)
    else:
        with smtplib.SMTP(host, port, timeout=timeout_seconds) as server:
            server.ehlo()
            server.starttls(context=tls_ctx)
            server.ehlo()
            server.login(user, smtp_password)
            server.sendmail(sender, [recipient], raw_bytes)

    att_note = f" with {len(valid_attachments)} PDF attachment(s)" if valid_attachments else ""
    return {
        "sent": True,
        "channel": "SMTP",
        "recipient": recipient,
        "host": host,
        "port": port,
        "attachmentCount": len(valid_attachments),
        "message": f"Sent email{att_note} to {recipient} via {host}:{port}.",
    }


def try_import_draft_mailcraft_cli(
    mailbox_path: str,
    eml_bytes: bytes,
) -> dict[str, Any]:
    cli = shutil.which("mailcraft-cli")
    if not cli:
        local_cli = Path.home() / ".local" / "bin" / "mailcraft-cli"
        if local_cli.is_file():
            cli = str(local_cli)
    if not cli:
        return {"imported": False, "reason": "mailcraft-cli not installed"}
    if not mailbox_path or not Path(mailbox_path).exists():
        return {"imported": False, "reason": "MailCraft mailbox file not found"}

    with tempfile.NamedTemporaryFile(suffix=".eml", delete=False) as tf:
        tf.write(eml_bytes)
        tmp_path = Path(tf.name)
    try:
        proc = subprocess.run(
            [cli, "import", mailbox_path, str(tmp_path)],
            capture_output=True,
            text=True,
            timeout=15,
            check=False,
        )
        if proc.returncode == 0:
            return {"imported": True, "cliPath": cli, "output": (proc.stdout or "").strip()[:240]}
        return {"imported": False, "reason": (proc.stderr or proc.stdout or f"exit {proc.returncode}").strip()[:240]}
    finally:
        try:
            tmp_path.unlink(missing_ok=True)
        except OSError:
            pass
