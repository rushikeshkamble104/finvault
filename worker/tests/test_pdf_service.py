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

        res = unlock_pdf(locked_pdf, unlocked_pdf, ["WRONG1", "RUSH1508", "WRONG2"])
        assert res["unlocked"] is True
        assert res["already_unlocked"] is False
        assert res["matched_candidate_index"] == 1
        assert unlocked_pdf.exists()

        extracted = extract_pdf_raw(unlocked_pdf)
        assert extracted["page_count"] == 1
        assert "SWIGGY" in extracted["pages"][0]["text"]
        assert "2,00,000.00" in extracted["pages"][0]["text"]


if __name__ == "__main__":
    test_unlock_and_extract_encrypted_pdf()
    print("Worker PDF unlock + extract test PASSED")
