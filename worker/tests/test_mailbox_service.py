import base64
from email.message import EmailMessage
import hashlib
import json
import mailbox
from pathlib import Path
import struct
import tempfile

from app.mailbox_service import MAILCRAFT_INDEX_PREFIX, _read_blob, extract_local_mailbox


def test_extracts_mailcraft_json_and_ignores_promo() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        mc_file = root / "export.mailcraft"
        pdf_bytes = b"%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF"
        payload = {
            "messages": {
                "1": {
                    "id": 1,
                    "messageId": "hdfc-stmt-1@hdfcbank.net",
                    "from": {"name": "HDFC Bank Cards", "address": "statements@hdfcbank.net"},
                    "subject": "Tata Neu Credit Card Statement Dec 2026",
                    "received": "2026-12-05T10:15:00Z",
                    "body": {
                        "text": "The password is your first 4 letters followed by DDMM.",
                        "html": "<p>The password is your first 4 letters followed by DDMM.</p>",
                    },
                    "attachments": [
                        {
                            "name": "statement_dec.pdf",
                            "mime": "application/pdf",
                            "data": base64.b64encode(pdf_bytes).decode("ascii"),
                        }
                    ],
                },
                "2": {
                    "id": 2,
                    "messageId": "promo-1@shop.example",
                    "from": {"name": "Shop", "address": "deals@shop.example"},
                    "subject": "Weekend flash sale!",
                    "received": "2026-12-06T10:00:00Z",
                    "body": {"text": "50% off sneakers today only."},
                    "attachments": [],
                },
            }
        }
        mc_file.write_text(json.dumps(payload), encoding="utf-8")

        res = extract_local_mailbox(mc_file, allowed_roots=[root])
        assert res["format"] == "mailcraft_json"
        assert res["totalScanned"] == 2
        assert res["matchedFinance"] == 1
        msg = res["messages"][0]
        assert msg["messageId"] == "local:hdfc-stmt-1@hdfcbank.net"
        assert msg["attachments"][0]["fileName"] == "statement_dec.pdf"
        assert base64.b64decode(msg["attachments"][0]["dataBase64"]) == pdf_bytes


def test_extracts_mailcraft_binary_index_with_external_blobs() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        idx_file = root / "mailbox.mailcraft"
        blobs_dir = root / "mailbox.mailcraft.blobs"

        body_bytes = b"Your e-account statement password is last 5 digits of mobile + DDMMYY."
        body_sha = hashlib.sha256(body_bytes).hexdigest()
        pdf_bytes = b"%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF"
        pdf_sha = hashlib.sha256(pdf_bytes).hexdigest()

        for sha, content in ((body_sha, body_bytes), (pdf_sha, pdf_bytes)):
            sub = blobs_dir / sha[:2]
            sub.mkdir(parents=True, exist_ok=True)
            (sub / sha).write_bytes(content)

        msg_json = json.dumps({
            "id": 42,
            "messageId": "sbi-stmt-42@sbi.co.in",
            "from": {"name": "SBI", "address": "cbssbi.cas@sbi.co.in"},
            "subject": "SBI e-Account Statement",
            "received": 1796000000,
            "body": {"text": ""},
            "attachments": [{"name": "sbi_dec.pdf", "mime": "application/pdf", "data": ""}],
        }).encode("utf-8")
        blobs_json = json.dumps({
            "text": [body_sha, len(body_bytes)],
            "attachments": [[pdf_sha, len(pdf_bytes)]],
        }).encode("utf-8")

        put_payload = b"\x00" + struct.pack("<Q", 42) + struct.pack("<I", len(msg_json)) + msg_json + blobs_json
        commit_payload = struct.pack("<I", 1)

        def frame(kind: int, payload: bytes) -> bytes:
            return struct.pack("<I", len(payload)) + bytes([kind]) + payload + b"\x00" * 16

        blob = MAILCRAFT_INDEX_PREFIX + struct.pack("<II", 5, 0) + frame(2, put_payload) + frame(4, commit_payload)
        idx_file.write_bytes(blob)

        res = extract_local_mailbox(idx_file, allowed_roots=[root])
        assert res["format"] == "mailcraft_index_v5"
        assert res["matchedFinance"] == 1
        msg = res["messages"][0]
        assert "last 5 digits of mobile" in msg["bodyText"]
        assert base64.b64decode(msg["attachments"][0]["dataBase64"]) == pdf_bytes


def test_extracts_mbox_and_eml_archives() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        tmp_dir = Path(tmp)
        mbox_path = tmp_dir / "finance.mbox"
        mb = mailbox.mbox(str(mbox_path))
        msg = EmailMessage()
        msg["From"] = "alerts@aubank.in"
        msg["Subject"] = "AU Bank Credit Card Transaction Alert"
        msg["Date"] = "Sun, 29 Nov 2026 12:00:00 +0530"
        msg["Message-ID"] = "<au-txn-1@aubank.in>"
        msg.set_content("INR 559.30 has been debited on your AU Card at COFFEE SHOP on 29-11-2026.")
        mb.add(msg)
        mb.flush()
        mb.close()

        res = extract_local_mailbox(mbox_path, allowed_roots=[tmp_dir])
        assert res["format"] == "mbox"
        assert res["matchedFinance"] == 1
        assert "559.30" in res["messages"][0]["bodyText"]

        eml_dir = tmp_dir / "emls"
        eml_dir.mkdir()
        (eml_dir / "alert.eml").write_bytes(msg.as_bytes())
        eml_res = extract_local_mailbox(eml_dir, allowed_roots=[tmp_dir])
        assert eml_res["format"] == "eml"
        assert eml_res["matchedFinance"] == 1


def test_rejects_path_traversal_and_bad_blobs() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        allowed = Path(tmp) / "allowed"
        allowed.mkdir()
        secret = Path(tmp) / "secret.mbox"
        secret.write_text("sensitive", encoding="utf-8")

        try:
            extract_local_mailbox(secret, allowed_roots=[allowed])
            assert False, "Expected PermissionError for path outside allowed roots"
        except PermissionError:
            pass

        blobs_dir = allowed / "blobs"
        blobs_dir.mkdir()
        assert _read_blob(blobs_dir, "../../etc/passwd") is None
        assert _read_blob(blobs_dir, "short") is None


if __name__ == "__main__":
    test_extracts_mailcraft_json_and_ignores_promo()
    test_extracts_mailcraft_binary_index_with_external_blobs()
    test_extracts_mbox_and_eml_archives()
    test_rejects_path_traversal_and_bad_blobs()
    print("Worker mailbox extraction tests PASSED")
