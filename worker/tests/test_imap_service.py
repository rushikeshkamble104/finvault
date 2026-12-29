from email.message import EmailMessage
from typing import Optional

from app.imap_service import (
    _validate_imap_host_ssrf,
    build_xoauth2_bytes,
    detect_imap_settings,
    stream_sync_imap,
    test_imap_connection,
)


class FakeImapClient:
    """In-memory fake IMAP4_SSL verifying readonly=True (EXAMINE), header-first skipping,
    and incremental UID / UIDVALIDITY behavior."""

    def __init__(self, messages, uid_validity=42):
        self.messages = messages  # dict[int, bytes]
        self.uid_validity = uid_validity
        self.logged_in = False
        self.last_password = None
        self.auth_mechanism = None
        self.xoauth2_bytes = None
        self.selected_folder = None
        self.selected_readonly = None
        self.full_fetches = []

    def login(self, user, password):
        assert user and password
        self.logged_in = True
        self.last_password = password
        return "OK", [b"Logged in"]

    def authenticate(self, mechanism, authobject):
        self.auth_mechanism = mechanism
        self.xoauth2_bytes = authobject(b"")
        return "OK", [b"Authenticated via XOAUTH2"]

    def select(self, folder, readonly=False):
        self.selected_folder = folder
        self.selected_readonly = readonly
        return "OK", [f"{len(self.messages)}".encode()]

    def response(self, code):
        if code == "UIDVALIDITY":
            return "UIDVALIDITY", [str(self.uid_validity).encode()]
        return code, [None]

    def uid(self, command, *args):
        cmd = command.lower()
        if cmd == "search":
            return "OK", [" ".join(str(u) for u in sorted(self.messages.keys())).encode()]
        if cmd == "fetch":
            uid = int(args[0])
            spec = args[1]
            raw = self.messages[uid]
            if "HEADER.FIELDS" in spec:
                header_only = raw.split(b"\r\n\r\n", 1)[0].split(b"\n\n", 1)[0] + b"\r\n\r\n"
                return "OK", [(b"1 (BODY[HEADER]", header_only)]
            self.full_fetches.append(uid)
            return "OK", [(b"1 (BODY[]", raw)]
        raise AssertionError(f"Unexpected IMAP command: {command}")

    def logout(self):
        return "BYE", [b"logout"]


def _make_email(sender: str, subject: str, body: str, msg_id: str, pdf: Optional[bytes] = None) -> bytes:
    msg = EmailMessage()
    msg["From"] = sender
    msg["Subject"] = subject
    msg["Date"] = "Wed, 16 Dec 2026 10:00:00 +0530"
    msg["Message-ID"] = msg_id
    msg.set_content(body)
    if pdf is not None:
        msg.add_attachment(pdf, maintype="application", subtype="pdf", filename="statement.pdf")
    return msg.as_bytes()


def test_imap_preset_detection_and_ssrf_block() -> None:
    cfg = detect_imap_settings("alice@gmail.com")
    assert cfg["host"] == "imap.gmail.com"
    assert cfg["port"] == 993

    try:
        _validate_imap_host_ssrf("127.0.0.1")
        assert False, "Expected PermissionError for loopback IMAP host"
    except PermissionError:
        pass


def test_streaming_readonly_skips_non_finance_and_tracks_uids() -> None:
    promo = _make_email("deals@shop.example", "50% off sneakers today!", "Buy now!", "<promo@shop.example>")
    stmt = _make_email(
        "statements@hdfcbank.net",
        "HDFC Credit Card Statement Dec 2026",
        "Your password is first 4 letters + DDMM.",
        "<hdfc-1@hdfcbank.net>",
        pdf=b"%PDF-1.4\n%%EOF",
    )
    fake = FakeImapClient({10: promo, 11: stmt}, uid_validity=77)

    test_res = test_imap_connection(
        "alice@gmail.com",
        "abcd efgh ijkl mnop",
        folder="[Gmail]/All Mail",
        connector=lambda h, p, ctx: fake,
    )
    assert test_res["ok"] is True
    assert test_res["readOnly"] is True
    assert fake.selected_readonly is True
    assert fake.selected_folder == '"[Gmail]/All Mail"'
    assert fake.last_password == "abcdefghijklmnop"

    sync1 = stream_sync_imap(
        "alice@gmail.com",
        "app-pass-16chars",
        expected_uid_validity=77,
        last_uid=0,
        connector=lambda h, p, ctx: fake,
    )
    assert sync1["headersScanned"] == 2
    assert sync1["skippedNonFinance"] == 1
    assert sync1["matchedFinance"] == 1
    assert sync1["lastUid"] == 11
    # Crucial storage guarantee: promo message body (uid 10) was NEVER downloaded!
    assert fake.full_fetches == [11]
    assert sync1["messages"][0]["attachments"][0]["fileName"] == "statement.pdf"

    # Incremental sync after UID 11 downloads zero messages
    fake2 = FakeImapClient({10: promo, 11: stmt}, uid_validity=77)
    sync2 = stream_sync_imap(
        "alice@gmail.com",
        "app-pass-16chars",
        expected_uid_validity=77,
        last_uid=11,
        connector=lambda h, p, ctx: fake2,
    )
    assert sync2["matchedFinance"] == 0
    assert sync2["headersScanned"] == 0

    # If UIDVALIDITY changes, cursor resets safely so nothing is missed
    fake3 = FakeImapClient({10: promo, 11: stmt}, uid_validity=99)
    sync3 = stream_sync_imap(
        "alice@gmail.com",
        "app-pass-16chars",
        expected_uid_validity=77,
        last_uid=11,
        connector=lambda h, p, ctx: fake3,
    )
    assert sync3["uidValidityReset"] is True
    assert sync3["matchedFinance"] == 1


def test_xoauth2_passwordless_imap_and_control_char_rejection() -> None:
    stmt = _make_email(
        "alerts@icicibank.com",
        "Transaction alert: Rs. 1,250 debited",
        "Your account was debited by INR 1,250 at COFFEE SHOP.",
        "<icici-1@icicibank.com>",
    )
    fake = FakeImapClient({20: stmt}, uid_validity=55)
    test_res = test_imap_connection(
        "alice@gmail.com",
        oauth_access_token="ya29.fake-access-token",
        folder="[Gmail]/All Mail",
        connector=lambda h, p, ctx: fake,
    )
    assert test_res["ok"] is True
    assert test_res["authMethod"] == "XOAUTH2"
    assert test_res["readOnly"] is True
    assert fake.logged_in is False
    assert fake.auth_mechanism == "XOAUTH2"
    assert fake.xoauth2_bytes == b"user=alice@gmail.com\x01auth=Bearer ya29.fake-access-token\x01\x01"
    assert fake.selected_folder == '"[Gmail]/All Mail"'

    sync_res = stream_sync_imap(
        "alice@gmail.com",
        oauth_access_token="ya29.fake-access-token",
        folder="[Gmail]/All Mail",
        connector=lambda h, p, ctx: fake,
    )
    assert sync_res["authMethod"] == "XOAUTH2"
    assert sync_res["matchedFinance"] == 1

    try:
        build_xoauth2_bytes("alice@gmail.com\r\nBAD", "tok")
        assert False, "Expected ValueError on CRLF in email"
    except ValueError:
        pass
    try:
        build_xoauth2_bytes("alice@gmail.com", "tok\x01bad")
        assert False, "Expected ValueError on SOH in token"
    except ValueError:
        pass


if __name__ == "__main__":
    test_imap_preset_detection_and_ssrf_block()
    test_streaming_readonly_skips_non_finance_and_tracks_uids()
    test_xoauth2_passwordless_imap_and_control_char_rejection()
    print("Worker streaming IMAP tests PASSED")
