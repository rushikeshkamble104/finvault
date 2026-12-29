package com.finvault.holdings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.ai.OllamaInsightProvider;
import com.finvault.security.SecurityAuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Month;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tightly coupled hybrid Natural-Language Portfolio Update engine.
 * Pass 1 runs a fast, zero-token deterministic parser handling compound clauses,
 * misplaced words, Indian numeric units (k/L/lakh/cr), percentages, dates,
 * value anchors ("IDFC 50000 FD"), and holding carry-over ("and target to 500000").
 * Pass 2 falls back to local Ollama (JSON mode, think=false, 20s timeout) only when
 * needed and strictly validates IDs and bounds against the authenticated user's holdings.
 * Every applied batch supports one-click Undo and writes full before->after audit logs.
 */
@Service
public class PortfolioAiCommandService {

    private static final Logger log = LoggerFactory.getLogger(PortfolioAiCommandService.class);
    private static final int MAX_UNDO_BATCHES = 50;
    private static final int OLLAMA_TIMEOUT_SECONDS = 20;

    private static final Pattern UPDATE_VERB_PAT = Pattern.compile(
            "(?i)\\b(update|set|change|edit|modify|make|adjust|mark|put|bump|correct|fix|raise|lower|reset|move|assign)\\b"
    );
    private static final Pattern SPLIT_CLAUSE_PAT = Pattern.compile(
            "(?i)(?:\\s*(?:;|\\n|&|\\band\\b|\\balso\\b|\\bthen\\b|\\bplus\\b)\\s*|,(?!\\d))"
    );
    private static final Pattern ISO_DATE_PAT = Pattern.compile("\\b(20\\d{2})-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])\\b");
    private static final Pattern DMY_DATE_PAT = Pattern.compile("\\b(0?[1-9]|[12]\\d|3[01])[/-](0?[1-9]|1[0-2])[/-](20\\d{2})\\b");
    private static final Pattern TEXT_DATE_PAT = Pattern.compile(
            "(?i)\\b(?:(0?[1-9]|[12]\\d|3[01])\\s+)?(jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\s+(20\\d{2})\\b"
    );
    private static final Pattern PERCENT_PAT = Pattern.compile(
            "(?i)(?<![a-z0-9])(\\d{1,2}(?:\\.\\d{1,4})?)\\s*(?:%|pct\\b|percent\\b|p\\.?a\\.?\\b)"
    );
    private static final Pattern AMOUNT_PAT = Pattern.compile(
            "(?i)(?:₹|rs\\.?|inr)?(\\d+(?:\\.\\d{1,4})?)(?:\\s*(crores?|cr|lakhs?|lacs?|l|thousands?|k)\\b)?"
    );
    private static final Pattern PRE_TARGET_PAT = Pattern.compile("(?i)(?:\\bto\\b|\\bas\\b|\\bat\\b|\\bequal\\s+to\\b|=|:)\\s*$");
    private static final Pattern FIELD_HINT_BEFORE_PAT = Pattern.compile(
            "(?i)(target|basis|invested|cost|goal|principal|balance|bal|current|actual|value|worth|amount|interest|rate|roi|yield|apr|maturity|matures|mature|due|renewal|renew|expiry|expires)\\b[^\\d]{0,18}$"
    );

    private static final Map<String, List<String>> BANK_ALIASES = Map.ofEntries(
            Map.entry("idfc", List.of("idfc")),
            Map.entry("hdfc", List.of("hdfc")),
            Map.entry("icici", List.of("icici")),
            Map.entry("axis", List.of("axis")),
            Map.entry("sbi", List.of("sbi", "state bank")),
            Map.entry("bom", List.of("bank of maharashtra", "maharashtra")),
            Map.entry("maharashtra", List.of("bank of maharashtra", "maharashtra")),
            Map.entry("au", List.of("au small", "au digital", "au bank")),
            Map.entry("hsbc", List.of("hsbc")),
            Map.entry("kotak", List.of("kotak")),
            Map.entry("scapia", List.of("federal", "scapia")),
            Map.entry("federal", List.of("federal")),
            Map.entry("cdsl", List.of("cdsl")),
            Map.entry("nsdl", List.of("nsdl")),
            Map.entry("zerodha", List.of("zerodha", "demat")),
            Map.entry("groww", List.of("groww"))
    );

    private static final Set<String> STOP_WORDS = Set.of(
            "update", "set", "change", "edit", "modify", "make", "adjust", "mark", "put", "bump", "correct", "fix",
            "raise", "lower", "reset", "the", "of", "to", "for", "on", "in", "my", "me", "and", "also", "then",
            "is", "as", "at", "by", "from", "with", "it", "this", "that", "please", "balance", "bal", "target",
            "basis", "invested", "cost", "goal", "principal", "current", "actual", "value", "worth", "amount",
            "interest", "rate", "roi", "yield", "apr", "pct", "percent", "pa", "maturity", "matures", "mature",
            "date", "due", "renewal", "renew", "expiry", "expires", "rs", "inr", "bank", "account", "acct", "holding"
    );

    private final HoldingRepository repository;
    private final OllamaInsightProvider ollama;
    private final SecurityAuditService audit;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, UndoBatch> undoStore = new ConcurrentHashMap<>();
    private final Deque<String> undoOrder = new ArrayDeque<>();

    public PortfolioAiCommandService(
            HoldingRepository repository,
            OllamaInsightProvider ollama,
            SecurityAuditService audit,
            ObjectMapper objectMapper
    ) {
        this.repository = repository;
        this.ollama = ollama;
        this.audit = audit;
        this.objectMapper = objectMapper;
    }

    public static boolean looksLikeUpdateCommand(String text) {
        if (text == null || text.isBlank()) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        if (!UPDATE_VERB_PAT.matcher(lower).find()) return false;
        boolean hasNumberOrDate = Pattern.compile("\\d").matcher(lower).find();
        boolean hasField = Pattern.compile("\\b(balance|bal|target|basis|invested|interest|rate|roi|maturity|fd|rd|bank|savings|stock|mf|mutual)\\b").matcher(lower).find();
        return hasNumberOrDate && hasField;
    }

    @Transactional
    public Map<String, Object> executeCommand(
            Long userId,
            String rawCommand,
            boolean previewOnly,
            Long holdingIdHint,
            String actor,
            String clientMode
    ) {
        long startNs = System.nanoTime();
        String command = rawCommand == null ? "" : rawCommand.trim();
        if (command.isEmpty()) {
            throw new IllegalArgumentException("Enter an update command (for example: \"update IDFC bank balance to 80000 and target to 500000\").");
        }

        List<HoldingEntity> holdings = userId != null
                ? repository.findByUserIdOrderByAssetTypeAscCurrentValueDesc(userId)
                : repository.findAllByOrderByAssetTypeAscCurrentValueDesc();
        if (holdings.isEmpty()) {
            return Map.of(
                    "applied", false,
                    "previewOnly", previewOnly,
                    "engine", "fast-rules",
                    "elapsedMs", elapsedMs(startNs),
                    "summary", "No portfolio holdings exist yet. Add an account or sync statements first.",
                    "changes", List.of(),
                    "ambiguous", List.of(),
                    "unresolved", List.of(command)
            );
        }

        ParseOutcome outcome = parseDeterministic(command, holdings, holdingIdHint);
        String engine = "fast-rules";

        boolean needsFallback = outcome.opsByHolding.isEmpty() && outcome.ambiguous.isEmpty();
        if (!needsFallback && !outcome.unresolved.isEmpty() && looksLikeUpdateCommand(String.join(" ", outcome.unresolved))) {
            needsFallback = true;
        }
        if (needsFallback && !ollama.listInstalledModels().isEmpty()) {
            try {
                ParseOutcome aiOutcome = parseWithOllama(command, holdings);
                if (!aiOutcome.opsByHolding.isEmpty()) {
                    if (outcome.opsByHolding.isEmpty()) {
                        outcome = aiOutcome;
                        engine = "local-ai:" + ollama.resolveActiveModel();
                    } else {
                        for (var entry : aiOutcome.opsByHolding.entrySet()) {
                            outcome.opsByHolding.merge(entry.getKey(), entry.getValue(), (existing, extra) -> {
                                existing.mergeMissing(extra);
                                return existing;
                            });
                        }
                        outcome.unresolved.clear();
                        engine = "hybrid:" + ollama.resolveActiveModel();
                    }
                }
            } catch (Exception ex) {
                log.warn("Local Ollama command fallback skipped: {}", ex.getMessage());
            }
        }

        Map<Long, HoldingEntity> byId = new HashMap<>();
        for (HoldingEntity h : holdings) byId.put(h.getId(), h);

        List<Map<String, Object>> changes = new ArrayList<>();
        List<UndoSnapshot> snapshots = new ArrayList<>();

        for (var entry : outcome.opsByHolding.entrySet()) {
            HoldingEntity entity = byId.get(entry.getKey());
            if (entity == null) continue;
            FieldPatch patch = entry.getValue();
            if (!patch.hasAnyChange()) continue;

            Map<String, Object> beforeMap = new LinkedHashMap<>();
            Map<String, Object> afterMap = new LinkedHashMap<>();
            List<String> diffParts = new ArrayList<>();

            UndoSnapshot snap = new UndoSnapshot(
                    entity.getId(),
                    entity.getCurrentValue(),
                    entity.getInvestedValue(),
                    entity.getInterestRate(),
                    entity.getMaturityDate()
            );

            if (patch.currentValue != null && !sameDecimal(entity.getCurrentValue(), patch.currentValue)) {
                beforeMap.put("currentValue", entity.getCurrentValue());
                afterMap.put("currentValue", patch.currentValue);
                diffParts.add("Current " + fmtVal(entity.getCurrentValue()) + " → " + fmtVal(patch.currentValue));
            }
            if (patch.investedValue != null && !sameDecimal(entity.getInvestedValue(), patch.investedValue)) {
                beforeMap.put("investedValue", entity.getInvestedValue());
                afterMap.put("investedValue", patch.investedValue);
                diffParts.add("Target/Basis " + fmtVal(entity.getInvestedValue()) + " → " + fmtVal(patch.investedValue));
            }
            if (patch.interestRate != null && !sameDecimal(entity.getInterestRate(), patch.interestRate)) {
                beforeMap.put("interestRate", entity.getInterestRate());
                afterMap.put("interestRate", patch.interestRate);
                diffParts.add("Rate " + fmtRate(entity.getInterestRate()) + " → " + fmtRate(patch.interestRate));
            }
            if (patch.maturityDate != null && !Objects.equals(entity.getMaturityDate(), patch.maturityDate)) {
                beforeMap.put("maturityDate", entity.getMaturityDate() == null ? null : entity.getMaturityDate().toString());
                afterMap.put("maturityDate", patch.maturityDate.toString());
                diffParts.add("Maturity " + (entity.getMaturityDate() == null ? "—" : entity.getMaturityDate()) + " → " + patch.maturityDate);
            }

            if (diffParts.isEmpty()) {
                // Requested value already matches stored value; report cleanly without needless write
                continue;
            }

            if (!previewOnly) {
                if (patch.currentValue != null) entity.setCurrentValue(patch.currentValue);
                if (patch.investedValue != null) entity.setInvestedValue(patch.investedValue);
                if (patch.interestRate != null) entity.setInterestRate(patch.interestRate);
                if (patch.maturityDate != null) entity.setMaturityDate(patch.maturityDate);
                repository.save(entity);
                snapshots.add(snap);

                audit.log(
                        "HOLDING_UPDATED",
                        actor != null && !actor.isBlank() ? actor : "user",
                        clientMode != null && !clientMode.isBlank() ? clientMode : "WEB",
                        "AI Edit " + entity.getAssetType() + " · " + entity.getInstitution() + " — " + entity.getName()
                                + " (" + String.join(", ", diffParts) + ")"
                );
            }

            Map<String, Object> changeRow = new LinkedHashMap<>();
            changeRow.put("holdingId", entity.getId());
            changeRow.put("assetType", entity.getAssetType());
            changeRow.put("institution", entity.getInstitution());
            changeRow.put("name", entity.getName());
            changeRow.put("before", beforeMap);
            changeRow.put("after", afterMap);
            changeRow.put("summary", String.join(", ", diffParts));
            changes.add(changeRow);
        }

        String undoToken = null;
        if (!previewOnly && !snapshots.isEmpty()) {
            undoToken = UUID.randomUUID().toString();
            synchronized (undoOrder) {
                undoStore.put(undoToken, new UndoBatch(userId, snapshots));
                undoOrder.addLast(undoToken);
                while (undoOrder.size() > MAX_UNDO_BATCHES) {
                    String oldest = undoOrder.pollFirst();
                    if (oldest != null) undoStore.remove(oldest);
                }
            }
        }

        boolean applied = !previewOnly && !changes.isEmpty();
        String summary;
        if (!changes.isEmpty()) {
            summary = (previewOnly ? "Preview: " : "Updated ")
                    + changes.size() + " holding" + (changes.size() == 1 ? "" : "s")
                    + (outcome.ambiguous.isEmpty() ? "." : " (" + outcome.ambiguous.size() + " ambiguous clause(s) need selection).");
        } else if (!outcome.ambiguous.isEmpty()) {
            summary = "Multiple holdings match — select the exact holding to update.";
        } else {
            summary = "No changes matched or values already match your current portfolio table.";
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("applied", applied);
        resp.put("previewOnly", previewOnly);
        resp.put("engine", engine);
        resp.put("elapsedMs", elapsedMs(startNs));
        resp.put("summary", summary);
        resp.put("changes", changes);
        resp.put("ambiguous", outcome.ambiguous);
        resp.put("unresolved", outcome.unresolved);
        resp.put("undoToken", undoToken);
        return resp;
    }

    @Transactional
    public Map<String, Object> undo(Long userId, String undoToken, String actor, String clientMode) {
        if (undoToken == null || undoToken.isBlank()) {
            throw new IllegalArgumentException("Missing undoToken.");
        }
        UndoBatch batch = undoStore.get(undoToken);
        if (batch == null || (userId != null && !Objects.equals(userId, batch.userId))) {
            throw new IllegalArgumentException("Undo batch expired or not found.");
        }
        undoStore.remove(undoToken);
        int restored = 0;
        for (UndoSnapshot snap : batch.snapshots) {
            Optional<HoldingEntity> opt = repository.findById(snap.holdingId);
            if (opt.isEmpty()) continue;
            HoldingEntity h = opt.get();
            if (userId != null && !Objects.equals(userId, h.getUserId())) continue;
            h.setCurrentValue(snap.currentValue);
            h.setInvestedValue(snap.investedValue);
            h.setInterestRate(snap.interestRate);
            h.setMaturityDate(snap.maturityDate);
            repository.save(h);
            restored++;
            audit.log(
                    "HOLDING_AI_UNDO",
                    actor != null && !actor.isBlank() ? actor : "user",
                    clientMode != null && !clientMode.isBlank() ? clientMode : "WEB",
                    "Reverted AI edit on " + h.getAssetType() + " · " + h.getInstitution() + " — " + h.getName()
            );
        }
        return Map.of(
                "undone", true,
                "restoredCount", restored,
                "summary", "Reverted " + restored + " holding" + (restored == 1 ? "" : "s") + " to exact previous values."
        );
    }

    ParseOutcome parseDeterministic(String rawCommand, List<HoldingEntity> holdings, Long holdingIdHint) {
        ParseOutcome outcome = new ParseOutcome();
        String[] rawClauses = SPLIT_CLAUSE_PAT.split(rawCommand.trim());
        HoldingEntity activeHolding = holdingIdHint != null
                ? holdings.stream().filter(h -> Objects.equals(h.getId(), holdingIdHint)).findFirst().orElse(null)
                : null;

        for (String rawClause : rawClauses) {
            String clause = rawClause.trim();
            if (clause.isEmpty()) continue;

            // Normalize commas inside Indian/international numbers: "5,00,000" -> "500000"
            String norm = removeNumericCommas(clause);
            String lower = norm.toLowerCase(Locale.ROOT);

            // Extract date first so year digits aren't misread as amounts
            ParsedDate parsedDate = extractDate(lower);
            String withoutDate = parsedDate != null
                    ? lower.substring(0, parsedDate.start) + " " + lower.substring(parsedDate.end)
                    : lower;

            // Extract percentage (e.g. 7%, 7.25 p.a., 7.5 percent)
            List<ParsedNum> percents = extractPercentages(withoutDate);
            String withoutPercents = maskRanges(withoutDate, percents);

            // Extract money / plain numbers
            List<ParsedNum> numbers = extractNumbers(withoutPercents);

            if (parsedDate == null && percents.isEmpty() && numbers.isEmpty()) {
                continue;
            }

            // Detect explicit asset type mentioned in this clause
            String inferredType = detectAssetType(withoutDate);
            boolean hasEntityHint = hasInstitutionOrNameHint(withoutDate, holdings);
            boolean mentionsType = inferredType != null;

            // Identify which numbers are field updates vs. holding anchor amounts (e.g. "IDFC 50000 FD to 7%")
            FieldPatch patch = new FieldPatch();
            BigDecimal anchorAmount = null;

            if (parsedDate != null) {
                patch.maturityDate = parsedDate.date;
            }
            if (!percents.isEmpty()) {
                patch.interestRate = percents.get(percents.size() - 1).value.setScale(2, RoundingMode.HALF_UP);
                // Any non-percent number in the same clause (e.g. "50000" in "IDFC 50000 FD to 7%") is a holding anchor
                if (!numbers.isEmpty()) {
                    anchorAmount = numbers.get(0).value;
                }
            } else if (!numbers.isEmpty()) {
                // Separate anchor vs target value(s)
                assignNumbersToPatch(withoutPercents, numbers, patch, amt -> {});
                // Check if the first number acted as an anchor (not after 'to'/'='/field keyword, followed by fd/rd/bank/target-num)
                if (numbers.size() >= 2 && patch.anchorCandidate != null) {
                    anchorAmount = patch.anchorCandidate;
                } else if (numbers.size() == 1 && !hasFieldKeyword(withoutPercents) && hasInterestKeyword(withoutPercents)) {
                    patch.interestRate = numbers.get(0).value.setScale(2, RoundingMode.HALF_UP);
                    patch.currentValue = null;
                }
            }

            // Clean up bare "interest ... 7" when "%" was omitted
            if (patch.interestRate == null && hasInterestKeyword(withoutPercents) && !numbers.isEmpty()) {
                ParsedNum last = numbers.get(numbers.size() - 1);
                if (last.value.compareTo(BigDecimal.ZERO) > 0 && last.value.compareTo(BigDecimal.valueOf(50)) <= 0) {
                    patch.interestRate = last.value.setScale(2, RoundingMode.HALF_UP);
                    if (sameDecimal(patch.currentValue, last.value)) patch.currentValue = null;
                    if (numbers.size() >= 2 && anchorAmount == null) anchorAmount = numbers.get(0).value;
                }
            }

            if (!patch.hasAnyChange()) {
                outcome.unresolved.add(clause);
                continue;
            }

            // Bounds validation
            if (patch.interestRate != null && (patch.interestRate.compareTo(BigDecimal.ZERO) <= 0 || patch.interestRate.compareTo(BigDecimal.valueOf(50)) > 0)) {
                outcome.unresolved.add(clause);
                continue;
            }
            if (patch.currentValue != null && patch.currentValue.compareTo(BigDecimal.ZERO) < 0) {
                outcome.unresolved.add(clause);
                continue;
            }
            if (patch.investedValue != null && patch.investedValue.compareTo(BigDecimal.ZERO) < 0) {
                outcome.unresolved.add(clause);
                continue;
            }

            HoldingEntity target;
            if (!hasEntityHint && !mentionsType && anchorAmount == null && activeHolding != null) {
                // Context carry-over (e.g. "and target to 500000")
                target = activeHolding;
            } else if (!hasEntityHint && !mentionsType && holdingIdHint != null && activeHolding != null) {
                target = activeHolding;
            } else {
                MatchResult mr = matchHolding(withoutDate, inferredType, anchorAmount, holdings);
                if (mr.ambiguous != null && !mr.ambiguous.isEmpty()) {
                    Map<String, Object> amb = new LinkedHashMap<>();
                    amb.put("clause", clause);
                    amb.put("candidates", mr.ambiguous.stream().map(h -> Map.of(
                            "id", h.getId(),
                            "assetType", h.getAssetType(),
                            "institution", h.getInstitution(),
                            "name", h.getName(),
                            "currentValue", h.getCurrentValue()
                    )).toList());
                    outcome.ambiguous.add(amb);
                    continue;
                }
                if (mr.best == null) {
                    if (activeHolding != null && !hasEntityHint && !mentionsType) {
                        target = activeHolding;
                    } else {
                        outcome.unresolved.add(clause);
                        continue;
                    }
                } else {
                    target = mr.best;
                }
            }

            activeHolding = target;
            outcome.opsByHolding.merge(target.getId(), patch, (existing, next) -> {
                existing.mergeMissing(next);
                return existing;
            });
        }

        return outcome;
    }

    private void assignNumbersToPatch(String text, List<ParsedNum> numbers, FieldPatch patch, java.util.function.Consumer<BigDecimal> ignored) {
        // Check if clause has explicit field-value pairs (e.g. "balance 80000 target 500000")
        List<ParsedNum> valueNums = new ArrayList<>();
        for (int i = 0; i < numbers.size(); i++) {
            ParsedNum n = numbers.get(i);
            String before = text.substring(Math.max(0, n.start - 26), n.start);
            String after = text.substring(n.end, Math.min(text.length(), n.end + 16));
            boolean isFollowedByType = after.matches("(?i)^\\s*(?:fd|rd|fixed|recurring|bank|savings|mf|stock|equity|deposit)\\b.*");
            boolean isPrecededByTarget = PRE_TARGET_PAT.matcher(before).find();
            boolean hasFieldBefore = FIELD_HINT_BEFORE_PAT.matcher(before).find();
            if (numbers.size() >= 2 && i == 0 && !isPrecededByTarget && !hasFieldBefore && (isFollowedByType || n.value.compareTo(BigDecimal.valueOf(100)) >= 0)) {
                // Likely an anchor amount like "IDFC 50000 FD"
                patch.anchorCandidate = n.value;
            } else {
                valueNums.add(n);
            }
        }
        if (valueNums.isEmpty()) {
            valueNums = numbers;
            patch.anchorCandidate = null;
        }

        for (ParsedNum n : valueNums) {
            String before = text.substring(Math.max(0, n.start - 28), n.start);
            String field = classifyField(before, text, valueNums.size() == 1);
            BigDecimal val = n.value.setScale(2, RoundingMode.HALF_UP);
            switch (field) {
                case "interestRate" -> {
                    if (val.compareTo(BigDecimal.ZERO) > 0 && val.compareTo(BigDecimal.valueOf(50)) <= 0) {
                        patch.interestRate = val;
                    }
                }
                case "investedValue" -> patch.investedValue = val;
                default -> patch.currentValue = val;
            }
        }
    }

    private String classifyField(String before, String fullClause, boolean singleNumber) {
        Matcher m = FIELD_HINT_BEFORE_PAT.matcher(before);
        String kw = null;
        while (m.find()) kw = m.group(1).toLowerCase(Locale.ROOT);
        if (kw == null && singleNumber) {
            if (Pattern.compile("(?i)\\b(target|basis|invested|cost|goal|principal)\\b").matcher(fullClause).find()) {
                return "investedValue";
            }
            if (hasInterestKeyword(fullClause)) {
                return "interestRate";
            }
        }
        if (kw != null) {
            if (Set.of("target", "basis", "invested", "cost", "goal", "principal").contains(kw)) return "investedValue";
            if (Set.of("interest", "rate", "roi", "yield", "apr").contains(kw)) return "interestRate";
        }
        return "currentValue";
    }

    private boolean hasFieldKeyword(String text) {
        return Pattern.compile("(?i)\\b(target|basis|invested|cost|goal|principal|balance|bal|current|actual|value|worth|amount)\\b").matcher(text).find();
    }

    private boolean hasInterestKeyword(String text) {
        return Pattern.compile("(?i)\\b(interest|rate|roi|yield|apr|pct|percent|p\\.?a\\.?)\\b").matcher(text).find();
    }

    private String detectAssetType(String lower) {
        if (Pattern.compile("\\b(fd|fds|fixed\\s+deposit|fixed)\\b").matcher(lower).find()) return "FD";
        if (Pattern.compile("\\b(rd|rds|recurring\\s+deposit|recurring)\\b").matcher(lower).find()) return "RD";
        if (Pattern.compile("\\b(mf|mutual\\s+funds?|mutual|folio|folios|sip)\\b").matcher(lower).find()) return "MF";
        if (Pattern.compile("\\b(stock|stocks|demat|equity|shares?|cdsl\\s+demat)\\b").matcher(lower).find()) return "STOCK";
        if (Pattern.compile("\\b(savings?|saving|current\\s+account|bank\\s+balance|bank\\s+account|checking)\\b").matcher(lower).find()) return "BANK";
        if (Pattern.compile("\\b(bank)\\b").matcher(lower).find() && !Pattern.compile("\\b(fd|rd|deposit|mf|stock)\\b").matcher(lower).find()) {
            return "BANK";
        }
        return null;
    }

    private boolean hasInstitutionOrNameHint(String lower, List<HoldingEntity> holdings) {
        for (String alias : BANK_ALIASES.keySet()) {
            if (Pattern.compile("\\b" + Pattern.quote(alias) + "\\b").matcher(lower).find()) {
                return true;
            }
        }
        for (String tok : meaningfulTokens(lower)) {
            if (tok.length() < 3) continue;
            for (HoldingEntity h : holdings) {
                String hay = (h.getInstitution() + " " + h.getName() + " " + (h.getAccountRef() == null ? "" : h.getAccountRef())).toLowerCase(Locale.ROOT);
                if (hay.contains(tok)) return true;
            }
        }
        return false;
    }

    private MatchResult matchHolding(String lower, String inferredType, BigDecimal anchorAmount, List<HoldingEntity> holdings) {
        List<String> tokens = meaningfulTokens(lower);
        Map<HoldingEntity, Integer> scores = new LinkedHashMap<>();

        for (HoldingEntity h : holdings) {
            int score = 0;
            String inst = (h.getInstitution() == null ? "" : h.getInstitution()).toLowerCase(Locale.ROOT);
            String name = (h.getName() == null ? "" : h.getName()).toLowerCase(Locale.ROOT);
            String ref = (h.getAccountRef() == null ? "" : h.getAccountRef()).toLowerCase(Locale.ROOT);
            String hay = inst + " " + name + " " + ref;

            // Bank alias matches
            for (var entry : BANK_ALIASES.entrySet()) {
                if (Pattern.compile("\\b" + Pattern.quote(entry.getKey()) + "\\b").matcher(lower).find()) {
                    for (String expanded : entry.getValue()) {
                        if (hay.contains(expanded)) {
                            score += 45;
                            break;
                        }
                    }
                }
            }

            // General token matches
            for (String tok : tokens) {
                if (tok.length() < 2) continue;
                if (inst.contains(tok)) score += 22;
                else if (name.contains(tok)) score += 20;
                else if (!ref.isEmpty() && ref.contains(tok)) score += 30;
            }

            // Asset type alignment
            if (inferredType != null) {
                if (inferredType.equals(h.getAssetType())) score += 40;
                else score -= 45;
            }

            // Anchor amount match (e.g. "IDFC 50000 FD" matches the FD with value 50000)
            if (anchorAmount != null && anchorAmount.compareTo(BigDecimal.ZERO) > 0) {
                if (nearAmount(h.getCurrentValue(), anchorAmount, BigDecimal.ONE)
                        || nearAmount(h.getInvestedValue(), anchorAmount, BigDecimal.ONE)) {
                    score += 45;
                } else if (withinPct(h.getCurrentValue(), anchorAmount, 0.05)
                        || withinPct(h.getInvestedValue(), anchorAmount, 0.05)) {
                    score += 22;
                }
            }

            scores.put(h, score);
        }

        List<Map.Entry<HoldingEntity, Integer>> ranked = scores.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .toList();
        if (ranked.isEmpty() || ranked.get(0).getValue() < 25) {
            return new MatchResult(null, List.of());
        }
        int bestScore = ranked.get(0).getValue();
        List<HoldingEntity> close = ranked.stream()
                .filter(e -> e.getValue() >= bestScore - 5 && e.getValue() >= 25)
                .map(Map.Entry::getKey)
                .toList();
        if (close.size() > 1) {
            return new MatchResult(null, close.subList(0, Math.min(5, close.size())));
        }
        return new MatchResult(ranked.get(0).getKey(), List.of());
    }

    private ParseOutcome parseWithOllama(String command, List<HoldingEntity> holdings) {
        List<Map<String, Object>> catalog = new ArrayList<>();
        for (HoldingEntity h : holdings) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", h.getId());
            m.put("type", h.getAssetType());
            m.put("inst", h.getInstitution());
            m.put("name", h.getName());
            m.put("cur", h.getCurrentValue());
            m.put("inv", h.getInvestedValue());
            if (h.getInterestRate() != null) m.put("rate", h.getInterestRate());
            if (h.getMaturityDate() != null) m.put("mat", h.getMaturityDate().toString());
            catalog.add(m);
        }
        String sys;
        try {
            sys = """
                    You map natural-language portfolio edit instructions to exact holding updates.
                    Only use holding IDs present in <HOLDINGS>. Omit fields not requested to change.
                    "balance"/"current value" -> currentValue; "target"/"basis"/"invested" -> investedValue;
                    "interest"/"rate"/"%" -> interestRate (0..50); "maturity" -> maturityDate (YYYY-MM-DD).
                    Return STRICT JSON: {"updates":[{"holdingId":1,"currentValue":null,"investedValue":null,"interestRate":null,"maturityDate":null}]}
                    <HOLDINGS>
                    """ + objectMapper.writeValueAsString(catalog) + "\n</HOLDINGS>";
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }

        String raw = ollama.answerJson(sys, command, OLLAMA_TIMEOUT_SECONDS, 350, null);
        ParseOutcome out = new ParseOutcome();
        try {
            JsonNode root = objectMapper.readTree(stripFences(raw));
            JsonNode arr = root.path("updates");
            if (!arr.isArray()) return out;
            Set<Long> validIds = new HashSet<>();
            for (HoldingEntity h : holdings) validIds.add(h.getId());
            for (JsonNode item : arr) {
                long hid = item.path("holdingId").asLong(-1);
                if (!validIds.contains(hid)) continue;
                FieldPatch p = new FieldPatch();
                if (item.hasNonNull("currentValue") && item.path("currentValue").isNumber()) {
                    BigDecimal v = item.path("currentValue").decimalValue().setScale(2, RoundingMode.HALF_UP);
                    if (v.signum() >= 0) p.currentValue = v;
                }
                if (item.hasNonNull("investedValue") && item.path("investedValue").isNumber()) {
                    BigDecimal v = item.path("investedValue").decimalValue().setScale(2, RoundingMode.HALF_UP);
                    if (v.signum() >= 0) p.investedValue = v;
                }
                if (item.hasNonNull("interestRate") && item.path("interestRate").isNumber()) {
                    BigDecimal v = item.path("interestRate").decimalValue().setScale(2, RoundingMode.HALF_UP);
                    if (v.signum() > 0 && v.compareTo(BigDecimal.valueOf(50)) <= 0) p.interestRate = v;
                }
                if (item.hasNonNull("maturityDate")) {
                    String ds = item.path("maturityDate").asText("").trim();
                    if (!ds.isEmpty()) {
                        try { p.maturityDate = LocalDate.parse(ds); } catch (Exception ignored) {}
                    }
                }
                if (p.hasAnyChange()) {
                    out.opsByHolding.merge(hid, p, (a, b) -> { a.mergeMissing(b); return a; });
                }
            }
        } catch (Exception e) {
            log.warn("Failed to parse Ollama portfolio update JSON: {}", e.getMessage());
        }
        return out;
    }

    private List<ParsedNum> extractPercentages(String text) {
        List<ParsedNum> out = new ArrayList<>();
        Matcher m = PERCENT_PAT.matcher(text);
        while (m.find()) {
            try {
                out.add(new ParsedNum(new BigDecimal(m.group(1)), m.start(), m.end()));
            } catch (Exception ignored) {}
        }
        return out;
    }

    private List<ParsedNum> extractNumbers(String text) {
        List<ParsedNum> out = new ArrayList<>();
        Matcher m = AMOUNT_PAT.matcher(text);
        while (m.find()) {
            String rawNum = m.group(1);
            String unit = m.group(2) == null ? "" : m.group(2).toLowerCase(Locale.ROOT);
            // Ignore digits embedded directly inside alphanumeric identifiers (e.g. "XXXX4451")
            int numStart = m.start(1);
            if (numStart > 0 && Character.isLetterOrDigit(text.charAt(numStart - 1)) && !m.group(0).startsWith("₹")) {
                continue;
            }
            if (m.end() < text.length() && Character.isLetterOrDigit(text.charAt(m.end()))) continue;
            try {
                BigDecimal val = new BigDecimal(rawNum);
                if (unit.startsWith("cr")) val = val.multiply(BigDecimal.valueOf(10_000_000L));
                else if (unit.startsWith("l")) val = val.multiply(BigDecimal.valueOf(100_000L));
                else if (unit.startsWith("k") || unit.startsWith("thousand")) val = val.multiply(BigDecimal.valueOf(1_000L));
                out.add(new ParsedNum(val, m.start(), m.end()));
            } catch (Exception ignored) {}
        }
        return out;
    }

    private ParsedDate extractDate(String lower) {
        Matcher iso = ISO_DATE_PAT.matcher(lower);
        if (iso.find()) {
            try {
                return new ParsedDate(LocalDate.parse(iso.group(0)), iso.start(), iso.end());
            } catch (Exception ignored) {}
        }
        Matcher dmy = DMY_DATE_PAT.matcher(lower);
        if (dmy.find()) {
            try {
                int d = Integer.parseInt(dmy.group(1));
                int mo = Integer.parseInt(dmy.group(2));
                int y = Integer.parseInt(dmy.group(3));
                return new ParsedDate(LocalDate.of(y, mo, d), dmy.start(), dmy.end());
            } catch (Exception ignored) {}
        }
        Matcher txt = TEXT_DATE_PAT.matcher(lower);
        if (txt.find()) {
            try {
                int d = txt.group(1) != null ? Integer.parseInt(txt.group(1)) : 1;
                Month mo = parseMonth(txt.group(2));
                int y = Integer.parseInt(txt.group(3));
                if (mo != null) return new ParsedDate(LocalDate.of(y, mo, d), txt.start(), txt.end());
            } catch (Exception ignored) {}
        }
        return null;
    }

    private Month parseMonth(String abbr) {
        return switch (abbr.toLowerCase(Locale.ROOT).substring(0, 3)) {
            case "jan" -> Month.JANUARY;
            case "feb" -> Month.FEBRUARY;
            case "mar" -> Month.MARCH;
            case "apr" -> Month.APRIL;
            case "may" -> Month.MAY;
            case "jun" -> Month.JUNE;
            case "jul" -> Month.JULY;
            case "aug" -> Month.AUGUST;
            case "sep" -> Month.SEPTEMBER;
            case "oct" -> Month.OCTOBER;
            case "nov" -> Month.NOVEMBER;
            case "dec" -> Month.DECEMBER;
            default -> null;
        };
    }

    private List<String> meaningfulTokens(String lower) {
        String[] parts = lower.split("[^a-z0-9]+");
        List<String> out = new ArrayList<>();
        for (String p : parts) {
            if (p.isBlank() || STOP_WORDS.contains(p) || p.matches("\\d+")) continue;
            out.add(p);
        }
        return out;
    }

    private String removeNumericCommas(String s) {
        return s.replaceAll("(?<=\\d),(?=\\d)", "");
    }

    private String maskRanges(String s, List<ParsedNum> ranges) {
        char[] arr = s.toCharArray();
        for (ParsedNum r : ranges) {
            for (int i = r.start; i < Math.min(r.end, arr.length); i++) arr[i] = ' ';
        }
        return new String(arr);
    }

    private String stripFences(String raw) {
        if (raw == null) return "{}";
        String c = raw.trim();
        if (c.startsWith("```")) {
            c = c.replaceFirst("^```[a-zA-Z]*\\s*", "").replaceFirst("\\s*```$", "").trim();
        }
        int s = c.indexOf('{');
        int e = c.lastIndexOf('}');
        return (s >= 0 && e > s) ? c.substring(s, e + 1) : c;
    }

    private boolean sameDecimal(BigDecimal a, BigDecimal b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        return a.compareTo(b) == 0;
    }

    private boolean nearAmount(BigDecimal actual, BigDecimal target, BigDecimal tolerance) {
        if (actual == null || target == null) return false;
        return actual.subtract(target).abs().compareTo(tolerance) <= 0;
    }

    private boolean withinPct(BigDecimal actual, BigDecimal target, double pct) {
        if (actual == null || target == null || target.signum() <= 0) return false;
        return actual.subtract(target).abs().doubleValue() <= target.doubleValue() * pct;
    }

    private String fmtVal(BigDecimal v) {
        return v == null ? "—" : "₹" + v.stripTrailingZeros().toPlainString();
    }

    private String fmtRate(BigDecimal r) {
        return r == null ? "—" : r.stripTrailingZeros().toPlainString() + "%";
    }

    private long elapsedMs(long startNs) {
        return Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
    }

    static class ParseOutcome {
        final Map<Long, FieldPatch> opsByHolding = new LinkedHashMap<>();
        final List<Map<String, Object>> ambiguous = new ArrayList<>();
        final List<String> unresolved = new ArrayList<>();
    }

    static class FieldPatch {
        BigDecimal currentValue;
        BigDecimal investedValue;
        BigDecimal interestRate;
        LocalDate maturityDate;
        BigDecimal anchorCandidate;

        boolean hasAnyChange() {
            return currentValue != null || investedValue != null || interestRate != null || maturityDate != null;
        }

        void mergeMissing(FieldPatch other) {
            if (other.currentValue != null) this.currentValue = other.currentValue;
            if (other.investedValue != null) this.investedValue = other.investedValue;
            if (other.interestRate != null) this.interestRate = other.interestRate;
            if (other.maturityDate != null) this.maturityDate = other.maturityDate;
        }
    }

    private record ParsedNum(BigDecimal value, int start, int end) {}
    private record ParsedDate(LocalDate date, int start, int end) {}
    private record MatchResult(HoldingEntity best, List<HoldingEntity> ambiguous) {}
    private record UndoSnapshot(Long holdingId, BigDecimal currentValue, BigDecimal investedValue, BigDecimal interestRate, LocalDate maturityDate) {}
    private record UndoBatch(Long userId, List<UndoSnapshot> snapshots) {}
}
