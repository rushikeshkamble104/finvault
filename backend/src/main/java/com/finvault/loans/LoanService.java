package com.finvault.loans;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;

@Service
public class LoanService {

    public static final Set<String> VALID_TYPES = Set.of(
            "HOME", "CAR", "PERSONAL", "EDUCATION", "GOLD", "CREDIT_CARD_EMI", "OTHER"
    );
    public static final Set<String> VALID_STATUSES = Set.of("ACTIVE", "CLOSED", "REVIEW");

    private final JdbcTemplate jdbc;

    public LoanService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Map<String, Object>> listLoans(Long userId) {
        return jdbc.queryForList(
                """
                SELECT id, user_id, lender, loan_type, account_ref,
                       principal_amount, outstanding_balance, interest_rate,
                       emi_amount, tenure_months, remaining_months,
                       start_date, next_due_date, status, source,
                       needs_review, review_reason, verified_by_user, notes,
                       source_email_id, source_document_id, last_mail_date, self_mail_sent_at,
                       self_mail_status, created_at, updated_at,
                       (
                           SELECT COUNT(*) FROM (
                               SELECT ld.document_id FROM loan_documents ld WHERE ld.loan_id = loans.id
                               UNION
                               SELECT loans.source_document_id WHERE loans.source_document_id IS NOT NULL
                           ) docs
                       ) AS document_count
                FROM loans
                WHERE user_id = ?
                ORDER BY
                    CASE status WHEN 'ACTIVE' THEN 0 WHEN 'REVIEW' THEN 1 ELSE 2 END,
                    needs_review DESC,
                    COALESCE(outstanding_balance, 0) DESC,
                    id DESC
                """,
                userId
        );
    }

    public Map<String, Object> getSummary(Long userId) {
        Map<String, Object> row = jdbc.queryForMap(
                """
                SELECT
                    COUNT(*) AS total_loans,
                    COUNT(*) FILTER (WHERE status = 'ACTIVE') AS active_loans,
                    COUNT(*) FILTER (WHERE status = 'REVIEW') AS review_only_loans,
                    COUNT(*) FILTER (WHERE status = 'CLOSED') AS closed_loans,
                    COUNT(*) FILTER (WHERE needs_review = TRUE) AS needs_review_count,
                    COALESCE(SUM(COALESCE(outstanding_balance, 0)) FILTER (WHERE status IN ('ACTIVE', 'REVIEW')), 0) AS total_liabilities,
                    COALESCE(SUM(COALESCE(emi_amount, 0)) FILTER (WHERE status = 'ACTIVE'), 0) AS total_monthly_emi
                FROM loans
                WHERE user_id = ?
                """,
                userId
        );
        BigDecimal totalLiabilities = toBd(row.get("total_liabilities"));
        BigDecimal totalMonthlyEmi = toBd(row.get("total_monthly_emi"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalLoans", asInt(row.get("total_loans")));
        out.put("activeLoans", asInt(row.get("active_loans")));
        out.put("reviewOnlyLoans", asInt(row.get("review_only_loans")));
        out.put("closedLoans", asInt(row.get("closed_loans")));
        out.put("needsReviewCount", asInt(row.get("needs_review_count")));
        out.put("totalLiabilities", totalLiabilities);
        out.put("totalMonthlyEmi", totalMonthlyEmi);
        return out;
    }

    public Optional<Map<String, Object>> getLoan(Long userId, Long loanId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM loans WHERE id = ? AND user_id = ?", loanId, userId
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Transactional
    public Map<String, Object> createLoan(Long userId, LoanInput input) {
        String lender = cleanRequired(input.lender(), "Lender is required.");
        String loanType = normalizeType(input.loanType());
        String status = normalizeStatus(input.status());
        String accountRef = trimToNull(input.accountRef());

        validateNumbers(input);

        Long id = jdbc.queryForObject(
                """
                INSERT INTO loans (
                    user_id, lender, loan_type, account_ref,
                    principal_amount, outstanding_balance, interest_rate,
                    emi_amount, tenure_months, remaining_months,
                    start_date, next_due_date, status, source,
                    needs_review, review_reason, verified_by_user, notes
                ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,'MANUAL',?,?,?,?)
                RETURNING id
                """,
                Long.class,
                userId,
                lender,
                loanType,
                accountRef,
                scaleOrNull(input.principalAmount(), 2),
                scaleOrNull(input.outstandingBalance(), 2),
                scaleOrNull(input.interestRate(), 3),
                scaleOrNull(input.emiAmount(), 2),
                input.tenureMonths(),
                input.remainingMonths(),
                toSqlDate(input.startDate()),
                toSqlDate(input.nextDueDate()),
                status,
                Boolean.TRUE.equals(input.needsReview()),
                trimToNull(input.reviewReason()),
                Boolean.TRUE.equals(input.verifiedByUser()),
                trimToNull(input.notes())
        );
        return getLoan(userId, id).orElseThrow();
    }

    @Transactional
    public Optional<Map<String, Object>> updateLoan(Long userId, Long loanId, LoanInput input) {
        Optional<Map<String, Object>> existingOpt = getLoan(userId, loanId);
        if (existingOpt.isEmpty()) return Optional.empty();
        validateNumbers(input);

        String lender = cleanRequired(input.lender(), "Lender is required.");
        String loanType = normalizeType(input.loanType());
        String status = normalizeStatus(input.status());
        String accountRef = trimToNull(input.accountRef());
        boolean verified = input.verifiedByUser() != null ? input.verifiedByUser() : true;
        boolean needsReview = input.needsReview() != null ? input.needsReview() : !verified;

        jdbc.update(
                """
                UPDATE loans
                SET lender = ?, loan_type = ?, account_ref = ?,
                    principal_amount = ?, outstanding_balance = ?, interest_rate = ?,
                    emi_amount = ?, tenure_months = ?, remaining_months = ?,
                    start_date = ?, next_due_date = ?, status = ?,
                    needs_review = ?, review_reason = ?, verified_by_user = ?,
                    notes = ?, updated_at = NOW()
                WHERE id = ? AND user_id = ?
                """,
                lender,
                loanType,
                accountRef,
                scaleOrNull(input.principalAmount(), 2),
                scaleOrNull(input.outstandingBalance(), 2),
                scaleOrNull(input.interestRate(), 3),
                scaleOrNull(input.emiAmount(), 2),
                input.tenureMonths(),
                input.remainingMonths(),
                toSqlDate(input.startDate()),
                toSqlDate(input.nextDueDate()),
                status,
                needsReview,
                needsReview ? trimToNull(input.reviewReason()) : null,
                verified,
                trimToNull(input.notes()),
                loanId,
                userId
        );
        return getLoan(userId, loanId);
    }

    @Transactional
    public Optional<Map<String, Object>> verifyLoan(Long userId, Long loanId) {
        int updated = jdbc.update(
                """
                UPDATE loans
                SET verified_by_user = TRUE,
                    needs_review = FALSE,
                    review_reason = NULL,
                    status = CASE WHEN status = 'REVIEW' THEN 'ACTIVE' ELSE status END,
                    updated_at = NOW()
                WHERE id = ? AND user_id = ?
                """,
                loanId, userId
        );
        return updated > 0 ? getLoan(userId, loanId) : Optional.empty();
    }

    @Transactional
    public boolean deleteLoan(Long userId, Long loanId) {
        return jdbc.update("DELETE FROM loans WHERE id = ? AND user_id = ?", loanId, userId) > 0;
    }

    public void recordSelfMailOutcome(Long userId, Long loanId, boolean sent, String channel) {
        String statusLabel = sent ? "SENT:" + channel : "DRAFT:" + channel;
        jdbc.update(
                """
                UPDATE loans
                SET self_mail_sent_at = CASE WHEN ? THEN NOW() ELSE self_mail_sent_at END,
                    self_mail_status = ?,
                    updated_at = NOW()
                WHERE id = ? AND user_id = ?
                """,
                sent,
                statusLabel.length() > 64 ? statusLabel.substring(0, 64) : statusLabel,
                loanId,
                userId
        );
    }

    /**
     * Scans archived finance_emails for non-promotional loan bills, card EMI confirmations,
     * and [FinVault Update] self-sent emails, cross-checking recurring EMI debits in transactions.
     */
    @Transactional
    public Map<String, Object> detectFromMail(Long userId, String userEmail) {
        List<Map<String, Object>> emails = jdbc.queryForList(
                """
                SELECT id, sender, subject, body_text, received_at
                FROM finance_emails
                WHERE user_id = ?
                  AND (
                      subject ILIKE '%loan%'
                      OR subject ILIKE '%emi%'
                      OR subject ILIKE '[FinVault Update]%'
                  )
                ORDER BY received_at ASC, id ASC
                """,
                userId
        );

        int scanned = emails.size();
        int skippedPromos = 0;
        int selfUpdatesApplied = 0;
        int upserted = 0;
        LocalDate today = LocalDate.now();

        // Group loan bill candidates by normalized key so we keep the latest bill & compute real EMI drop evidence
        Map<String, List<LoanMailParser.ParsedLoanCandidate>> grouped = new LinkedHashMap<>();

        for (Map<String, Object> em : emails) {
            Long emailId = em.get("id") instanceof Number n ? n.longValue() : null;
            String sender = str(em.get("sender"));
            String subject = str(em.get("subject"));
            String body = str(em.get("body_text"));
            Instant receivedAt = em.get("received_at") instanceof Timestamp ts ? ts.toInstant() : Instant.now();
            LocalDate mailDate = receivedAt.atZone(ZoneOffset.UTC).toLocalDate();

            if (LoanMailParser.isSelfUpdateEmail(subject, body)) {
                if (tryApplySelfUpdateEmail(userId, userEmail, sender, subject, body, receivedAt)) {
                    selfUpdatesApplied++;
                }
                continue;
            }
            if (LoanMailParser.isPromotionalEmail(sender, subject, body)) {
                skippedPromos++;
                continue;
            }

            Optional<LoanMailParser.ParsedLoanCandidate> candOpt =
                    LoanMailParser.parseEmail(emailId, sender, subject, body, mailDate, today);
            if (candOpt.isEmpty()) continue;

            LoanMailParser.ParsedLoanCandidate cand = candOpt.get();
            String key = cand.lender().toUpperCase(Locale.ROOT) + "|"
                    + (cand.accountRef() == null ? cand.loanType() : cand.accountRef().toUpperCase(Locale.ROOT));
            grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(cand);
        }

        // Lookup recurring EMI debits per lender from real transactions (require >= 2 matching monthly debits)
        Map<String, RecurringEmi> recurringEmis = findRecurringEmiDebits(userId);

        for (List<LoanMailParser.ParsedLoanCandidate> list : grouped.values()) {
            // Keep latest by mailDate / dueDate
            list.sort(Comparator.comparing(
                    c -> c.nextDueDate() != null ? c.nextDueDate() : c.mailDate(),
                    Comparator.nullsLast(Comparator.naturalOrder())
            ));
            LoanMailParser.ParsedLoanCandidate latest = list.get(list.size() - 1);

            BigDecimal matchedEmi = latest.emiAmount();
            String reason = latest.reviewReason();
            if (matchedEmi == null) {
                RecurringEmi rec = recurringEmis.get(latest.lender().toUpperCase(Locale.ROOT));
                if (rec != null && rec.count() >= 2) {
                    matchedEmi = rec.amount();
                    boolean exactDropObserved = false;
                    if (list.size() >= 2 && latest.outstandingBalance() != null) {
                        for (int i = list.size() - 1; i >= 1; i--) {
                            BigDecimal curr = list.get(i).outstandingBalance();
                            BigDecimal prev = list.get(i - 1).outstandingBalance();
                            if (curr != null && prev != null) {
                                BigDecimal drop = prev.subtract(curr).abs();
                                if (drop.subtract(matchedEmi).abs().compareTo(new BigDecimal("1.00")) <= 0) {
                                    exactDropObserved = true;
                                    break;
                                }
                            }
                        }
                    }
                    reason = "Extracted from Google Pay bill (Bill Amount ₹"
                            + (latest.outstandingBalance() != null ? latest.outstandingBalance().toPlainString() : "unknown")
                            + " as of " + (latest.nextDueDate() != null ? latest.nextDueDate() : latest.mailDate())
                            + ") + matching recurring debit EMI ₹" + matchedEmi.toPlainString()
                            + " (" + rec.count() + "x" + (exactDropObserved ? ", exact balance drop confirmed" : "")
                            + "). Interest rate, original principal, loan type, and remaining tenure are missing — please review & verify.";
                }
            }

            if (upsertMailCandidate(userId, latest, matchedEmi, reason)) {
                upserted++;
            }
        }

        // Also parse ICICI Bank Credit Card PDF statement EMI summary tables (captures active & closed card EMIs!)
        int iciciStatementEmis = detectIciciStatementEmis(userId, today);
        upserted += iciciStatementEmis;

        // Also parse SBI Bank PDF "LOAN / OD ACCOUNTS" tables (sanctioned principal, ROI, tenure, recovered principal/interest)
        int sbiStatementLoans = detectSbiStatementLoans(userId, today);
        upserted += sbiStatementLoans;

        // Auto-link any matching source documents from email threads into loan_documents
        linkExistingEmailDocuments(userId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("scannedEmails", scanned);
        result.put("skippedPromotions", skippedPromos);
        result.put("loansDetectedOrUpdated", upserted);
        result.put("iciciStatementEmis", iciciStatementEmis);
        result.put("sbiStatementLoans", sbiStatementLoans);
        result.put("selfUpdatesApplied", selfUpdatesApplied);
        return result;
    }

    private int detectSbiStatementLoans(Long userId, LocalDate today) {
        List<Map<String, Object>> docs = jdbc.queryForList(
                """
                SELECT id, period_ym, raw_extracted_json::text AS raw_json
                FROM documents
                WHERE user_id = ?
                  AND bank_name = 'SBI'
                  AND raw_extracted_json IS NOT NULL
                  AND raw_extracted_json::text ILIKE '%LOAN / OD ACCOUNTS%'
                ORDER BY period_ym ASC, id ASC
                """,
                userId
        );
        int count = 0;
        for (Map<String, Object> d : docs) {
            Long docId = ((Number) d.get("id")).longValue();
            String periodYm = str(d.get("period_ym"));
            String rawJson = str(d.get("raw_json"));
            List<LoanMailParser.ParsedLoanCandidate> cands =
                    LoanMailParser.parseSbiLoanStatementTables(docId, periodYm, rawJson, today);
            for (LoanMailParser.ParsedLoanCandidate c : cands) {
                Long loanId = upsertSbiStatementLoan(userId, docId, c, periodYm);
                if (loanId != null) {
                    linkDocumentToLoan(userId, loanId, docId, "SBI Statement " + periodYm.replace('_', '-'));
                    count++;
                }
            }
        }
        return count;
    }

    private Long upsertSbiStatementLoan(Long userId, Long docId, LoanMailParser.ParsedLoanCandidate c, String periodYm) {
        String acctSuffix = c.accountRef().replaceAll("\\D", "");
        List<Map<String, Object>> existing = jdbc.queryForList(
                """
                SELECT id, source, verified_by_user, outstanding_balance, last_mail_date
                FROM loans
                WHERE user_id = ? AND UPPER(lender) = 'SBI'
                  AND (UPPER(account_ref) = UPPER(?) OR (? <> '' AND account_ref LIKE '%' || ?))
                LIMIT 1
                """,
                userId, c.accountRef(), acctSuffix, acctSuffix
        );
        if (!existing.isEmpty()) {
            Map<String, Object> row = existing.get(0);
            Long id = ((Number) row.get("id")).longValue();
            BigDecimal existingBal = row.get("outstanding_balance") instanceof BigDecimal bd ? bd : null;
            // Keep lower (more recently paid down) balance from a fresher Google Pay bill while filling exact principal/ROI/tenure
            BigDecimal keepBal = (existingBal != null && c.outstandingBalance() != null && existingBal.compareTo(c.outstandingBalance()) < 0)
                    ? existingBal
                    : c.outstandingBalance();
            jdbc.update(
                    """
                    UPDATE loans
                    SET principal_amount = COALESCE(?, principal_amount),
                        outstanding_balance = COALESCE(?, outstanding_balance),
                        interest_rate = COALESCE(?, interest_rate),
                        emi_amount = COALESCE(?, emi_amount),
                        tenure_months = COALESCE(?, tenure_months),
                        remaining_months = COALESCE(?, remaining_months),
                        start_date = COALESCE(?, start_date),
                        next_due_date = COALESCE(?, next_due_date),
                        review_reason = ?,
                        source_document_id = ?,
                        updated_at = NOW()
                    WHERE id = ? AND user_id = ?
                    """,
                    c.principalAmount(), keepBal, c.interestRate(), c.emiAmount(),
                    c.tenureMonths(), c.remainingMonths(),
                    toSqlDate(c.startDate()), toSqlDate(c.nextDueDate()),
                    c.reviewReason(), docId, id, userId
            );
            return id;
        }
        return upsertStatementLoan(userId, docId, c);
    }

    private int detectIciciStatementEmis(Long userId, LocalDate today) {
        List<Map<String, Object>> docs = jdbc.queryForList(
                """
                SELECT id, period_ym, raw_extracted_json::text AS raw_json
                FROM documents
                WHERE user_id = ?
                  AND bank_name = 'ICICI_Bank'
                  AND product_name = 'Credit_Card'
                  AND raw_extracted_json IS NOT NULL
                  AND raw_extracted_json::text ILIKE '%EMI/Loan Amount%'
                ORDER BY period_ym ASC, id ASC
                """,
                userId
        );
        int count = 0;
        for (Map<String, Object> d : docs) {
            Long docId = ((Number) d.get("id")).longValue();
            String periodYm = str(d.get("period_ym"));
            String rawJson = str(d.get("raw_json"));
            List<LoanMailParser.ParsedLoanCandidate> cands =
                    LoanMailParser.parseIciciStatementEmiTable(docId, periodYm, rawJson, today);
            for (LoanMailParser.ParsedLoanCandidate c : cands) {
                Long loanId = upsertStatementLoan(userId, docId, c);
                if (loanId != null) {
                    linkDocumentToLoan(userId, loanId, docId, "ICICI Statement " + periodYm.replace('_', '-'));
                    count++;
                }
            }
        }
        return count;
    }

    private Long upsertStatementLoan(Long userId, Long docId, LoanMailParser.ParsedLoanCandidate c) {
        List<Map<String, Object>> existing = jdbc.queryForList(
                """
                SELECT id, source, verified_by_user, last_mail_date
                FROM loans
                WHERE user_id = ? AND UPPER(lender) = UPPER(?)
                  AND (
                      (principal_amount = ? AND start_date = ?)
                      OR (
                          COALESCE(UPPER(account_ref), UPPER(loan_type)) = COALESCE(UPPER(?), UPPER(?))
                          AND (principal_amount IS NULL OR ABS(principal_amount - ?) < 1.00)
                      )
                  )
                LIMIT 1
                """,
                userId, c.lender(), c.principalAmount(), toSqlDate(c.startDate()),
                c.accountRef(), c.loanType(), c.principalAmount()
        );
        if (!existing.isEmpty()) {
            Map<String, Object> row = existing.get(0);
            Long id = ((Number) row.get("id")).longValue();
            boolean verified = Boolean.TRUE.equals(row.get("verified_by_user"));
            String src = str(row.get("source"));
            if (verified || "SELF_MAIL_UPDATE".equals(src) || "MANUAL".equals(src)) {
                jdbc.update(
                        "UPDATE loans SET source_document_id = COALESCE(?, source_document_id), updated_at = NOW() WHERE id = ? AND user_id = ?",
                        docId, id, userId
                );
                return id;
            }
            jdbc.update(
                    """
                    UPDATE loans
                    SET account_ref = ?,
                        principal_amount = COALESCE(?, principal_amount),
                        outstanding_balance = COALESCE(?, outstanding_balance),
                        interest_rate = COALESCE(?, interest_rate),
                        emi_amount = COALESCE(?, emi_amount),
                        tenure_months = COALESCE(?, tenure_months),
                        remaining_months = COALESCE(?, remaining_months),
                        start_date = COALESCE(?, start_date),
                        next_due_date = COALESCE(?, next_due_date),
                        status = ?, needs_review = ?, review_reason = ?,
                        source_document_id = ?, last_mail_date = COALESCE(?, last_mail_date),
                        updated_at = NOW()
                    WHERE id = ? AND user_id = ?
                    """,
                    c.accountRef(), c.principalAmount(), c.outstandingBalance(), c.interestRate(),
                    c.emiAmount(), c.tenureMonths(), c.remainingMonths(),
                    toSqlDate(c.startDate()), toSqlDate(c.nextDueDate()),
                    c.status(), c.needsReview(), c.reviewReason(),
                    docId, toSqlDate(c.mailDate()), id, userId
            );
            return id;
        }
        return jdbc.queryForObject(
                """
                INSERT INTO loans (
                    user_id, lender, loan_type, account_ref,
                    principal_amount, outstanding_balance, interest_rate,
                    emi_amount, tenure_months, remaining_months,
                    start_date, next_due_date, status, source,
                    needs_review, review_reason, verified_by_user,
                    source_document_id, last_mail_date
                ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,'MAIL_AUTO',?,?,FALSE,?,?)
                RETURNING id
                """,
                Long.class,
                userId, c.lender(), c.loanType(), c.accountRef(),
                c.principalAmount(), c.outstandingBalance(), c.interestRate(),
                c.emiAmount(), c.tenureMonths(), c.remainingMonths(),
                toSqlDate(c.startDate()), toSqlDate(c.nextDueDate()), c.status(),
                c.needsReview(), c.reviewReason(), docId, toSqlDate(c.mailDate())
        );
    }

    public void linkDocumentToLoan(Long userId, Long loanId, Long documentId, String label) {
        if (userId == null || loanId == null || documentId == null) return;
        jdbc.update(
                """
                INSERT INTO loan_documents (user_id, loan_id, document_id, label)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (loan_id, document_id) DO NOTHING
                """,
                userId, loanId, documentId,
                (label == null || label.isBlank()) ? "Attached PDF" : (label.length() > 160 ? label.substring(0, 160) : label)
        );
    }

    public boolean unlinkDocumentFromLoan(Long userId, Long loanId, Long documentId) {
        int removed = jdbc.update(
                "DELETE FROM loan_documents WHERE user_id = ? AND loan_id = ? AND document_id = ?",
                userId, loanId, documentId
        );
        jdbc.update(
                "UPDATE loans SET source_document_id = NULL WHERE user_id = ? AND id = ? AND source_document_id = ?",
                userId, loanId, documentId
        );
        return removed > 0;
    }

    public List<Map<String, Object>> listLoanDocuments(Long userId, Long loanId) {
        return jdbc.queryForList(
                """
                SELECT DISTINCT d.id, d.bank_name, d.product_name, d.period_ym, d.status,
                       d.source_subject, d.password_hint,
                       (d.file_path_unlocked IS NOT NULL AND d.file_path_unlocked <> '') AS has_unlocked_file,
                       (d.file_path_locked IS NOT NULL AND d.file_path_locked <> '') AS has_locked_file,
                       COALESCE(ld.label, d.source_subject, d.product_name) AS label,
                       d.created_at
                FROM documents d
                LEFT JOIN loan_documents ld ON ld.document_id = d.id AND ld.loan_id = ? AND ld.user_id = ?
                LEFT JOIN loans l ON l.id = ? AND l.user_id = ?
                WHERE d.user_id = ?
                  AND (ld.loan_id IS NOT NULL OR l.source_document_id = d.id)
                ORDER BY d.period_ym DESC, d.id DESC
                """,
                loanId, userId, loanId, userId, userId
        );
    }

    private void linkExistingEmailDocuments(Long userId) {
        try {
            jdbc.update(
                    """
                    INSERT INTO loan_documents (user_id, loan_id, document_id, label)
                    SELECT l.user_id, l.id, d.id, COALESCE(d.source_subject, d.product_name)
                    FROM loans l
                    JOIN finance_emails fe ON fe.id = l.source_email_id AND fe.user_id = l.user_id
                    JOIN documents d ON d.gmail_message_id = fe.gmail_message_id AND d.user_id = l.user_id
                    WHERE l.user_id = ?
                    ON CONFLICT (loan_id, document_id) DO NOTHING
                    """,
                    userId
            );
        } catch (Exception ignored) {
        }
    }

    /**
     * Parses and applies a [FinVault Update] email only when sent by the user's own email address
     * and only when newer than the stored row. Safe to call during MailCraft/Gmail sync.
     */
    @Transactional
    public boolean tryApplySelfUpdateEmail(
            Long userId,
            String userEmail,
            String sender,
            String subject,
            String body,
            Instant receivedAt
    ) {
        if (userId == null || userEmail == null || userEmail.isBlank()) return false;
        if (!LoanMailParser.isSelfUpdateEmail(subject, body)) return false;
        // Strict sender verification: ignore spoofed emails from other senders
        if (sender == null || !sender.toLowerCase(Locale.ROOT).contains(userEmail.trim().toLowerCase(Locale.ROOT))) {
            return false;
        }
        Optional<LoanMailParser.ParsedSelfUpdate> parsedOpt = LoanMailParser.parseSelfUpdate(subject, body);
        if (parsedOpt.isEmpty()) return false;
        LoanMailParser.ParsedSelfUpdate parsed = parsedOpt.get();
        if (!"LOAN".equals(parsed.entity())) return false;

        JsonNode d = parsed.data();
        String lender = d.path("lender").asText("").trim();
        if (lender.isEmpty()) return false;
        String loanType = normalizeType(d.path("loanType").asText("OTHER"));
        String accountRef = trimToNull(d.path("accountRef").asText(null));
        String status = normalizeStatus(d.path("status").asText("ACTIVE"));
        BigDecimal principal = readDecimal(d, "principalAmount");
        BigDecimal balance = readDecimal(d, "outstandingBalance");
        BigDecimal rate = readDecimal(d, "interestRate");
        BigDecimal emi = readDecimal(d, "emiAmount");
        Integer tenure = readInt(d, "tenureMonths");
        Integer remaining = readInt(d, "remainingMonths");
        LocalDate startDate = LoanMailParser.parseFlexibleDate(d.path("startDate").asText(null));
        LocalDate nextDueDate = LoanMailParser.parseFlexibleDate(d.path("nextDueDate").asText(null));
        String notes = trimToNull(d.path("notes").asText(null));
        LocalDate mailDate = receivedAt != null
                ? receivedAt.atZone(ZoneOffset.UTC).toLocalDate()
                : LocalDate.now();
        Instant updateInstant = parseInstantSafe(parsed.updatedAt(), receivedAt != null ? receivedAt : Instant.now());

        List<Map<String, Object>> existing = jdbc.queryForList(
                """
                SELECT id, updated_at FROM loans
                WHERE user_id = ? AND UPPER(lender) = UPPER(?)
                  AND COALESCE(UPPER(account_ref), UPPER(loan_type)) = COALESCE(UPPER(?), UPPER(?))
                """,
                userId, lender, accountRef, loanType
        );
        if (!existing.isEmpty()) {
            Map<String, Object> row = existing.get(0);
            Long id = ((Number) row.get("id")).longValue();
            if (row.get("updated_at") instanceof Timestamp ts && ts.toInstant().isAfter(updateInstant)) {
                return false; // do not overwrite newer local edit with older self-mail
            }
            jdbc.update(
                    """
                    UPDATE loans
                    SET loan_type = ?, principal_amount = ?, outstanding_balance = ?, interest_rate = ?,
                        emi_amount = ?, tenure_months = ?, remaining_months = ?,
                        start_date = ?, next_due_date = ?, status = ?,
                        source = 'SELF_MAIL_UPDATE', needs_review = FALSE, review_reason = NULL,
                        verified_by_user = TRUE, notes = ?, last_mail_date = ?, updated_at = ?
                    WHERE id = ? AND user_id = ?
                    """,
                    loanType, scaleOrNull(principal, 2), scaleOrNull(balance, 2), scaleOrNull(rate, 3),
                    scaleOrNull(emi, 2), tenure, remaining,
                    toSqlDate(startDate), toSqlDate(nextDueDate), status,
                    notes, toSqlDate(mailDate), Timestamp.from(updateInstant),
                    id, userId
            );
            return true;
        }

        jdbc.update(
                """
                INSERT INTO loans (
                    user_id, lender, loan_type, account_ref,
                    principal_amount, outstanding_balance, interest_rate,
                    emi_amount, tenure_months, remaining_months,
                    start_date, next_due_date, status, source,
                    needs_review, review_reason, verified_by_user, notes,
                    last_mail_date, created_at, updated_at
                ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,'SELF_MAIL_UPDATE',FALSE,NULL,TRUE,?,?,?,?)
                """,
                userId, lender, loanType, accountRef,
                scaleOrNull(principal, 2), scaleOrNull(balance, 2), scaleOrNull(rate, 3),
                scaleOrNull(emi, 2), tenure, remaining,
                toSqlDate(startDate), toSqlDate(nextDueDate), status,
                notes, toSqlDate(mailDate), Timestamp.from(updateInstant), Timestamp.from(updateInstant)
        );
        return true;
    }

    private boolean upsertMailCandidate(
            Long userId,
            LoanMailParser.ParsedLoanCandidate c,
            BigDecimal resolvedEmi,
            String resolvedReason
    ) {
        List<Map<String, Object>> existing = jdbc.queryForList(
                """
                SELECT id, source, verified_by_user, last_mail_date
                FROM loans
                WHERE user_id = ? AND UPPER(lender) = UPPER(?)
                  AND COALESCE(UPPER(account_ref), UPPER(loan_type)) = COALESCE(UPPER(?), UPPER(?))
                """,
                userId, c.lender(), c.accountRef(), c.loanType()
        );
        if (!existing.isEmpty()) {
            Map<String, Object> row = existing.get(0);
            Long id = ((Number) row.get("id")).longValue();
            boolean verified = Boolean.TRUE.equals(row.get("verified_by_user"));
            String src = str(row.get("source"));
            LocalDate prevMailDate = row.get("last_mail_date") instanceof Date d ? d.toLocalDate() : null;
            LocalDate incomingDate = c.nextDueDate() != null ? c.nextDueDate() : c.mailDate();

            // Never clobber user-verified or self-mail-updated loan metadata with older or unverified mail
            if (verified || "SELF_MAIL_UPDATE".equals(src) || "MANUAL".equals(src)) {
                if (c.outstandingBalance() != null && incomingDate != null
                        && (prevMailDate == null || incomingDate.isAfter(prevMailDate))) {
                    jdbc.update(
                            """
                            UPDATE loans
                            SET outstanding_balance = ?, next_due_date = COALESCE(?, next_due_date),
                                last_mail_date = ?, source_email_id = COALESCE(?, source_email_id),
                                updated_at = NOW()
                            WHERE id = ? AND user_id = ?
                            """,
                            c.outstandingBalance(), toSqlDate(c.nextDueDate()), toSqlDate(incomingDate),
                            c.sourceEmailId(), id, userId
                    );
                    return true;
                }
                return false;
            }

            jdbc.update(
                    """
                    UPDATE loans
                    SET principal_amount = COALESCE(?, principal_amount),
                        outstanding_balance = COALESCE(?, outstanding_balance),
                        interest_rate = COALESCE(?, interest_rate),
                        emi_amount = COALESCE(?, emi_amount),
                        tenure_months = COALESCE(?, tenure_months),
                        remaining_months = COALESCE(?, remaining_months),
                        start_date = COALESCE(?, start_date),
                        next_due_date = COALESCE(?, next_due_date),
                        status = ?, needs_review = ?, review_reason = ?,
                        source_email_id = COALESCE(?, source_email_id),
                        last_mail_date = COALESCE(?, last_mail_date),
                        updated_at = NOW()
                    WHERE id = ? AND user_id = ?
                    """,
                    c.principalAmount(), c.outstandingBalance(), c.interestRate(), resolvedEmi,
                    c.tenureMonths(), c.remainingMonths(), toSqlDate(c.startDate()), toSqlDate(c.nextDueDate()),
                    c.status(), c.needsReview(), resolvedReason, c.sourceEmailId(), toSqlDate(incomingDate),
                    id, userId
            );
            return true;
        }

        LocalDate incomingDate = c.nextDueDate() != null ? c.nextDueDate() : c.mailDate();
        jdbc.update(
                """
                INSERT INTO loans (
                    user_id, lender, loan_type, account_ref,
                    principal_amount, outstanding_balance, interest_rate,
                    emi_amount, tenure_months, remaining_months,
                    start_date, next_due_date, status, source,
                    needs_review, review_reason, verified_by_user,
                    source_email_id, last_mail_date
                ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,'MAIL_AUTO',?,?,FALSE,?,?)
                """,
                userId, c.lender(), c.loanType(), c.accountRef(),
                c.principalAmount(), c.outstandingBalance(), c.interestRate(),
                resolvedEmi, c.tenureMonths(), c.remainingMonths(),
                toSqlDate(c.startDate()), toSqlDate(c.nextDueDate()), c.status(),
                c.needsReview(), resolvedReason, c.sourceEmailId(), toSqlDate(incomingDate)
        );
        return true;
    }

    private record RecurringEmi(BigDecimal amount, int count) {
    }

    private Map<String, RecurringEmi> findRecurringEmiDebits(Long userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                SELECT merchant, amount, COUNT(*) AS cnt
                FROM transactions
                WHERE user_id = ?
                  AND txn_type = 'DEBIT'
                  AND category = 'EMI & Loans'
                  AND (merchant ILIKE '%direct debit%' OR description ILIKE '%DIRECT DR%')
                  AND amount >= 1000
                GROUP BY merchant, amount
                HAVING COUNT(*) >= 2
                ORDER BY COUNT(*) DESC, amount DESC
                """,
                userId
        );
        Map<String, RecurringEmi> map = new HashMap<>();
        for (Map<String, Object> r : rows) {
            String lender = LoanMailParser.inferLender(str(r.get("merchant"))).toUpperCase(Locale.ROOT);
            map.putIfAbsent(lender, new RecurringEmi(toBd(r.get("amount")).setScale(2, RoundingMode.HALF_UP), asInt(r.get("cnt"))));
        }
        return map;
    }

    private void validateNumbers(LoanInput input) {
        checkNonNeg(input.principalAmount(), "Principal amount");
        checkNonNeg(input.outstandingBalance(), "Outstanding balance");
        checkNonNeg(input.emiAmount(), "EMI amount");
        if (input.interestRate() != null && (input.interestRate().compareTo(BigDecimal.ZERO) < 0
                || input.interestRate().compareTo(new BigDecimal("100")) > 0)) {
            throw new IllegalArgumentException("Interest rate must be between 0% and 100%.");
        }
        if (input.tenureMonths() != null && input.tenureMonths() < 0) {
            throw new IllegalArgumentException("Tenure months cannot be negative.");
        }
        if (input.remainingMonths() != null && input.remainingMonths() < 0) {
            throw new IllegalArgumentException("Remaining months cannot be negative.");
        }
    }

    private void checkNonNeg(BigDecimal v, String label) {
        if (v != null && v.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException(label + " cannot be negative.");
        }
    }

    private String cleanRequired(String s, String msg) {
        if (s == null || s.isBlank()) throw new IllegalArgumentException(msg);
        return s.trim();
    }

    private String trimToNull(String s) {
        if (s == null || s.isBlank()) return null;
        return s.trim();
    }

    private String normalizeType(String raw) {
        if (raw == null || raw.isBlank()) return "OTHER";
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return VALID_TYPES.contains(up) ? up : "OTHER";
    }

    private String normalizeStatus(String raw) {
        if (raw == null || raw.isBlank()) return "ACTIVE";
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return VALID_STATUSES.contains(up) ? up : "ACTIVE";
    }

    private BigDecimal scaleOrNull(BigDecimal v, int scale) {
        return v == null ? null : v.setScale(scale, RoundingMode.HALF_UP);
    }

    private Date toSqlDate(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    private BigDecimal toBd(Object o) {
        if (o instanceof BigDecimal bd) return bd;
        if (o instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        return BigDecimal.ZERO;
    }

    private int asInt(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private BigDecimal readDecimal(JsonNode node, String field) {
        JsonNode child = node.path(field);
        if (child.isMissingNode() || child.isNull()) return null;
        if (child.isNumber()) return child.decimalValue();
        return LoanMailParser.parseMoney(child.asText(""));
    }

    private Integer readInt(JsonNode node, String field) {
        JsonNode child = node.path(field);
        if (child.isMissingNode() || child.isNull()) return null;
        if (child.isIntegralNumber()) return child.asInt();
        try {
            return Integer.parseInt(child.asText("").trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private Instant parseInstantSafe(String iso, Instant fallback) {
        if (iso == null || iso.isBlank()) return fallback;
        try {
            return Instant.parse(iso);
        } catch (Exception ignored) {
            return fallback;
        }
    }

    public record LoanInput(
            String lender,
            String loanType,
            String accountRef,
            BigDecimal principalAmount,
            BigDecimal outstandingBalance,
            BigDecimal interestRate,
            BigDecimal emiAmount,
            Integer tenureMonths,
            Integer remainingMonths,
            LocalDate startDate,
            LocalDate nextDueDate,
            String status,
            Boolean needsReview,
            String reviewReason,
            Boolean verifiedByUser,
            String notes
    ) {
    }
}
