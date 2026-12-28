from pathlib import Path
import tempfile

import pikepdf
import pymupdf

from app.pdf_service import extract_pdf_raw, unlock_pdf


def test_unlock_and_extract_encrypted_pdf() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        tmp_dir = Path(tmp)
        plain_pdf = tmp_dir / "plain.pdf"
        locked_pdf = tmp_dir / "locked.pdf"
        unlocked_pdf = tmp_dir / "out" / "unlocked.pdf"

        # Generate a sample statement PDF
        doc = pymupdf.open()
        page = doc.new_page()
        page.insert_text((72, 72), "Credit Limit: Rs. 2,00,000.00\n12/12/2026 SWIGGY 640.00")
        doc.save(plain_pdf)
        doc.close()

        # Encrypt with a typical Indian bank password pattern
        with pikepdf.open(plain_pdf) as pdf:
            pdf.save(
                locked_pdf,
                encryption=pikepdf.Encryption(owner="owner123", user="RUSH1508", R=6),
            )

        res = unlock_pdf(locked_pdf, unlocked_pdf, ["WRONG1", "RUSH1508", "WRONG2"], allowed_root=tmp_dir)
        assert res["unlocked"] is True
        assert res["already_unlocked"] is False
        assert res["matched_candidate_index"] == 1
        assert unlocked_pdf.exists()

        extracted = extract_pdf_raw(unlocked_pdf, allowed_root=tmp_dir)
        assert extracted["page_count"] == 1
        assert "SWIGGY" in extracted["pages"][0]["text"]
        assert "2,00,000.00" in extracted["pages"][0]["text"]


def test_rejects_traversal_and_non_pdf() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp) / "vault"
        root.mkdir()
        outside = Path(tmp) / "outside.pdf"
        outside.write_bytes(b"%PDF-1.4\n%%EOF")
        fake_pdf = root / "fake.pdf"
        fake_pdf.write_text("not a pdf", encoding="utf-8")

        try:
            extract_pdf_raw(outside, allowed_root=root)
            assert False, "Expected PermissionError outside vault root"
        except PermissionError:
            pass

        try:
            unlock_pdf(outside, root / "out.pdf", [], allowed_root=root)
            assert False, "Expected PermissionError for traversal input"
        except PermissionError:
            pass

        try:
            extract_pdf_raw(fake_pdf, allowed_root=root)
            assert False, "Expected ValueError for invalid PDF header"
        except ValueError:
            pass


if __name__ == "__main__":
    test_unlock_and_extract_encrypted_pdf()
    test_rejects_traversal_and_non_pdf()
    print("Worker PDF unlock + extract test PASSED")
