package com.finvault.mobile.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.finvault.mobile.crypto.VaultCryptoEngine
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Local-only SQLite store for FinVault Android.
 * All PII / card / identity secrets are encrypted with AES-256-GCM before insertion.
 */
class FinVaultDatabase(
    context: Context,
    private val crypto: VaultCryptoEngine = VaultCryptoEngine(),
) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS vault_config (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                kdf_algorithm TEXT NOT NULL,
                kdf_iterations INTEGER NOT NULL,
                salt_b64 TEXT NOT NULL,
                verifier_cipher_b64 TEXT NOT NULL,
                verifier_iv_b64 TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS vault_secrets (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                label TEXT NOT NULL UNIQUE,
                bank_name TEXT,
                product_name TEXT,
                encrypted_payload TEXT NOT NULL,
                iv_b64 TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS holdings (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                asset_type TEXT NOT NULL,
                institution TEXT NOT NULL,
                name TEXT NOT NULL,
                account_ref TEXT,
                current_value REAL NOT NULL DEFAULT 0,
                invested_value REAL NOT NULL DEFAULT 0,
                interest_rate REAL,
                maturity_date TEXT,
                source TEXT NOT NULL DEFAULT 'MANUAL'
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS transactions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                txn_date TEXT NOT NULL,
                merchant TEXT NOT NULL,
                description TEXT,
                amount REAL NOT NULL,
                txn_type TEXT NOT NULL,
                category TEXT NOT NULL DEFAULT 'Uncategorized',
                source TEXT NOT NULL DEFAULT 'MANUAL',
                dedup_hash TEXT UNIQUE
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS credit_card_cycles (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                bank_name TEXT NOT NULL,
                card_name TEXT NOT NULL,
                period_ym TEXT NOT NULL,
                credit_limit REAL NOT NULL DEFAULT 0,
                statement_due REAL NOT NULL DEFAULT 0,
                minimum_due REAL NOT NULL DEFAULT 0,
                UNIQUE (bank_name, card_name, period_ym)
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    // ---- Vault Operations ----

    fun isVaultInitialized(): Boolean {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM vault_config WHERE id = 1", null).use { c ->
            return c.moveToFirst() && c.getInt(0) > 0
        }
    }

    fun isVaultUnlocked(): Boolean = crypto.isUnlocked()

    fun lockoutSecondsRemaining(): Long = crypto.lockoutSecondsRemaining()

    fun initializeVault(passphrase: String) {
        check(!isVaultInitialized()) { "Vault is already initialized." }
        val cfg = crypto.createConfig(passphrase)
        val cv = ContentValues().apply {
            put("id", 1)
            put("kdf_algorithm", cfg.kdfAlgorithm)
            put("kdf_iterations", cfg.kdfIterations)
            put("salt_b64", cfg.saltB64)
            put("verifier_cipher_b64", cfg.verifierCipherB64)
            put("verifier_iv_b64", cfg.verifierIvB64)
        }
        writableDatabase.insertOrThrow("vault_config", null, cv)
    }

    fun unlockVault(passphrase: String): Boolean {
        val cfg = loadVaultConfig() ?: throw IllegalStateException("Vault is not initialized yet.")
        return crypto.unlock(passphrase, cfg)
    }

    fun lockVault() {
        crypto.lock()
    }

    private fun loadVaultConfig(): VaultCryptoEngine.VaultConfigData? {
        readableDatabase.rawQuery(
            "SELECT kdf_algorithm, kdf_iterations, salt_b64, verifier_cipher_b64, verifier_iv_b64 FROM vault_config WHERE id = 1",
            null
        ).use { c ->
            if (!c.moveToFirst()) return null
            return VaultCryptoEngine.VaultConfigData(
                kdfAlgorithm = c.getString(0),
                kdfIterations = c.getInt(1),
                saltB64 = c.getString(2),
                verifierCipherB64 = c.getString(3),
                verifierIvB64 = c.getString(4),
            )
        }
    }

    fun upsertSecret(label: String, bankName: String, productName: String, jsonObject: JSONObject) {
        val enc = crypto.encrypt(jsonObject.toString())
        val cv = ContentValues().apply {
            put("label", label.trim())
            put("bank_name", bankName.trim())
            put("product_name", productName.trim())
            put("encrypted_payload", enc.cipherB64)
            put("iv_b64", enc.ivB64)
        }
        writableDatabase.insertWithOnConflict("vault_secrets", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun listSecrets(): List<VaultSecretSummary> {
        if (!crypto.isUnlocked()) return emptyList()
        val out = mutableListOf<VaultSecretSummary>()
        readableDatabase.rawQuery(
            "SELECT id, label, bank_name, product_name, encrypted_payload, iv_b64 FROM vault_secrets ORDER BY label",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val label = c.getString(1)
                val bank = c.getString(2) ?: ""
                val prod = c.getString(3) ?: ""
                val masked = try {
                    val obj = JSONObject(crypto.decrypt(c.getString(4), c.getString(5)))
                    summarizeMasked(obj)
                } catch (_: Exception) {
                    "Encrypted"
                }
                out += VaultSecretSummary(id, label, bank, prod, masked)
            }
        }
        return out
    }

    fun revealSecret(id: Long): JSONObject? {
        if (!crypto.isUnlocked()) return null
        readableDatabase.rawQuery(
            "SELECT encrypted_payload, iv_b64 FROM vault_secrets WHERE id = ?",
            arrayOf(id.toString())
        ).use { c ->
            if (!c.moveToFirst()) return null
            return JSONObject(crypto.decrypt(c.getString(0), c.getString(1)))
        }
    }

    fun deleteSecret(id: Long) {
        writableDatabase.delete("vault_secrets", "id = ?", arrayOf(id.toString()))
    }

    private fun summarizeMasked(obj: JSONObject): String {
        val parts = mutableListOf<String>()
        val name = obj.optString("fullName").trim()
        if (name.isNotEmpty()) parts += name.split(Regex("\\s+")).first()
        val mob = obj.optString("mobileNumber").replace(Regex("[^0-9]"), "")
        if (mob.length >= 4) parts += "Mob ••••${mob.takeLast(4)}"
        val pan = obj.optString("pan").trim()
        if (pan.length >= 6) parts += "PAN ${pan.take(3)}••${pan.takeLast(2)}"
        val cardLast4 = obj.optString("cardLast4").ifEmpty {
            obj.optString("cardNumber").replace(Regex("[^0-9]"), "").takeLast(4)
        }
        if (cardLast4.length == 4) parts += "Card **$cardLast4"
        if (obj.optString("customPassword").isNotEmpty()) parts += "Custom password saved"
        return if (parts.isEmpty()) "Encrypted secret" else parts.joinToString(" · ")
    }

    // ---- .fvault Encrypted Backup Export/Import (Desktop Compatible!) ----

    fun exportVaultBundleJson(): String {
        val cfg = loadVaultConfig() ?: throw IllegalStateException("Vault is not initialized yet.")
        val secretsArr = JSONArray()
        readableDatabase.rawQuery(
            "SELECT label, bank_name, product_name, encrypted_payload, iv_b64 FROM vault_secrets ORDER BY label",
            null
        ).use { c ->
            while (c.moveToNext()) {
                secretsArr.put(
                    JSONObject().apply {
                        put("label", c.getString(0))
                        put("bank_name", c.getString(1) ?: JSONObject.NULL)
                        put("product_name", c.getString(2) ?: JSONObject.NULL)
                        put("encrypted_payload", c.getString(3))
                        put("iv_b64", c.getString(4))
                    }
                )
            }
        }
        return JSONObject().apply {
            put("format", "fvault-v1")
            put("kdf_algorithm", cfg.kdfAlgorithm)
            put("kdf_iterations", cfg.kdfIterations)
            put("salt_b64", cfg.saltB64)
            put("verifier_cipher_b64", cfg.verifierCipherB64)
            put("verifier_iv_b64", cfg.verifierIvB64)
            put("secrets", secretsArr)
        }.toString(2)
    }

    fun importVaultBundleJson(rawJson: String): Int {
        val root = JSONObject(rawJson)
        val format = root.optString("format", "fvault-v1")
        require(format == "fvault-v1") { "Unsupported vault bundle format: $format" }
        val cfg = VaultCryptoEngine.VaultConfigData(
            kdfAlgorithm = root.getString("kdf_algorithm"),
            kdfIterations = root.getInt("kdf_iterations"),
            saltB64 = root.getString("salt_b64"),
            verifierCipherB64 = root.getString("verifier_cipher_b64"),
            verifierIvB64 = root.getString("verifier_iv_b64"),
        )
        crypto.validateConfig(cfg)
        val secrets = root.optJSONArray("secrets") ?: JSONArray()
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("vault_secrets", null, null)
            db.delete("vault_config", null, null)
            db.insertOrThrow(
                "vault_config",
                null,
                ContentValues().apply {
                    put("id", 1)
                    put("kdf_algorithm", cfg.kdfAlgorithm)
                    put("kdf_iterations", cfg.kdfIterations)
                    put("salt_b64", cfg.saltB64)
                    put("verifier_cipher_b64", cfg.verifierCipherB64)
                    put("verifier_iv_b64", cfg.verifierIvB64)
                }
            )
            for (i in 0 until secrets.length()) {
                val s = secrets.getJSONObject(i)
                db.insertWithOnConflict(
                    "vault_secrets",
                    null,
                    ContentValues().apply {
                        put("label", s.getString("label"))
                        put("bank_name", if (s.isNull("bank_name")) null else s.optString("bank_name"))
                        put("product_name", if (s.isNull("product_name")) null else s.optString("product_name"))
                        put("encrypted_payload", s.getString("encrypted_payload"))
                        put("iv_b64", s.getString("iv_b64"))
                    },
                    SQLiteDatabase.CONFLICT_REPLACE
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        crypto.lock()
        return secrets.length()
    }

    // ---- Holdings CRUD ----

    fun listHoldings(assetType: String? = null): List<Holding> {
        val out = mutableListOf<Holding>()
        val sql = if (assetType.isNullOrBlank()) {
            "SELECT id, asset_type, institution, name, account_ref, current_value, invested_value, interest_rate, maturity_date, source FROM holdings ORDER BY asset_type ASC, current_value DESC"
        } else {
            "SELECT id, asset_type, institution, name, account_ref, current_value, invested_value, interest_rate, maturity_date, source FROM holdings WHERE asset_type = ? ORDER BY current_value DESC"
        }
        val args = if (assetType.isNullOrBlank()) null else arrayOf(assetType.uppercase())
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out += Holding(
                    id = c.getLong(0),
                    assetType = c.getString(1),
                    institution = c.getString(2),
                    name = c.getString(3),
                    accountRef = c.getString(4) ?: "",
                    currentValue = c.getDouble(5),
                    investedValue = c.getDouble(6),
                    interestRate = if (c.isNull(7)) null else c.getDouble(7),
                    maturityDate = c.getString(8),
                    source = c.getString(9) ?: "MANUAL",
                )
            }
        }
        return out
    }

    fun saveHolding(h: Holding) {
        val cv = ContentValues().apply {
            put("asset_type", h.assetType.uppercase())
            put("institution", h.institution.trim())
            put("name", h.name.trim())
            put("account_ref", h.accountRef.trim())
            put("current_value", h.currentValue)
            put("invested_value", h.investedValue)
            if (h.interestRate != null) put("interest_rate", h.interestRate) else putNull("interest_rate")
            if (!h.maturityDate.isNullOrBlank()) put("maturity_date", h.maturityDate.trim()) else putNull("maturity_date")
            put("source", h.source)
        }
        if (h.id > 0L) {
            writableDatabase.update("holdings", cv, "id = ?", arrayOf(h.id.toString()))
        } else {
            writableDatabase.insertOrThrow("holdings", null, cv)
        }
    }

    fun deleteHolding(id: Long) {
        writableDatabase.delete("holdings", "id = ?", arrayOf(id.toString()))
    }

    // ---- Transactions ----

    fun listTransactions(search: String = "", txnType: String = ""): List<FinanceTransaction> {
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (txnType.isNotBlank()) {
            clauses += "txn_type = ?"
            args += txnType.uppercase()
        }
        if (search.isNotBlank()) {
            clauses += "(LOWER(merchant) LIKE ? OR LOWER(COALESCE(description,'')) LIKE ?)"
            val like = "%${search.trim().lowercase()}%"
            args += like
            args += like
        }
        val where = if (clauses.isEmpty()) "" else "WHERE ${clauses.joinToString(" AND ")}"
        val out = mutableListOf<FinanceTransaction>()
        readableDatabase.rawQuery(
            "SELECT id, txn_date, merchant, description, amount, txn_type, category, source FROM transactions $where ORDER BY txn_date DESC, id DESC LIMIT 200",
            if (args.isEmpty()) null else args.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                out += FinanceTransaction(
                    id = c.getLong(0),
                    txnDate = c.getString(1),
                    merchant = c.getString(2),
                    description = c.getString(3) ?: "",
                    amount = c.getDouble(4),
                    txnType = c.getString(5),
                    category = c.getString(6) ?: "Uncategorized",
                    source = c.getString(7) ?: "MANUAL",
                )
            }
        }
        return out
    }

    fun insertTransactionIfAbsent(t: FinanceTransaction): Boolean {
        val category = if (t.category == "Uncategorized" || t.category.isBlank()) {
            categorize(t.merchant, t.description, t.txnType)
        } else {
            t.category
        }
        val hash = VaultCryptoEngine.computeTxnDedupHash(t.txnDate, t.merchant, t.amount, t.txnType, t.source)
        val cv = ContentValues().apply {
            put("txn_date", t.txnDate)
            put("merchant", t.merchant.trim())
            put("description", t.description.trim())
            put("amount", t.amount)
            put("txn_type", t.txnType.uppercase())
            put("category", category)
            put("source", t.source.uppercase())
            put("dedup_hash", hash)
        }
        val rowId = writableDatabase.insertWithOnConflict("transactions", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        return rowId != -1L
    }

    fun listCreditCardCycles(): List<CreditCardCycle> {
        val out = mutableListOf<CreditCardCycle>()
        readableDatabase.rawQuery(
            "SELECT id, bank_name, card_name, period_ym, credit_limit, statement_due, minimum_due FROM credit_card_cycles ORDER BY period_ym DESC, bank_name ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out += CreditCardCycle(
                    id = c.getLong(0),
                    bankName = c.getString(1),
                    cardName = c.getString(2),
                    periodYm = c.getString(3),
                    creditLimit = c.getDouble(4),
                    statementDue = c.getDouble(5),
                    minimumDue = c.getDouble(6),
                )
            }
        }
        return out
    }

    // ---- Analytics & Deterministic Summaries ----

    fun computePortfolioSummary(): PortfolioSummary {
        val holdings = listHoldings()
        val allocation = holdings.groupBy { it.assetType }
            .map { (type, list) ->
                AllocationItem(
                    assetType = type,
                    count = list.size,
                    currentValue = list.sumOf { it.currentValue },
                    investedValue = list.sumOf { it.investedValue },
                )
            }
            .sortedByDescending { it.currentValue }

        val monthly = computeMonthlySeries()
        val latest = monthly.lastOrNull()
        val cycles = listCreditCardCycles()
        val latestPerCard = cycles.groupBy { "${it.bankName}::${it.cardName}" }
            .values
            .mapNotNull { list -> list.maxByOrNull { it.periodYm } }

        return PortfolioSummary(
            netWorth = holdings.sumOf { it.currentValue },
            totalInvested = holdings.sumOf { it.investedValue },
            monthlyIncome = latest?.income ?: 0.0,
            monthlySpend = latest?.spend ?: 0.0,
            cashflowMonth = latest?.month ?: LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM")),
            totalLimit = latestPerCard.sumOf { it.creditLimit },
            totalDue = latestPerCard.sumOf { it.statementDue },
            allocation = allocation,
        )
    }

    fun computeMonthlySeries(): List<MonthlyPoint> {
        val map = sortedMapOf<String, Pair<Double, Double>>()
        readableDatabase.rawQuery(
            "SELECT SUBSTR(txn_date, 1, 7) AS ym, txn_type, SUM(amount) FROM transactions GROUP BY ym, txn_type ORDER BY ym ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val ym = c.getString(0) ?: continue
                val type = c.getString(1) ?: "DEBIT"
                val sum = c.getDouble(2)
                val prev = map[ym] ?: (0.0 to 0.0)
                map[ym] = if (type.equals("CREDIT", true)) (prev.first + sum to prev.second) else (prev.first to prev.second + sum)
            }
        }
        return map.map { (ym, pair) -> MonthlyPoint(ym, pair.first, pair.second) }
    }

    fun computeTopCategories(): List<CategoryTotal> {
        val out = mutableListOf<CategoryTotal>()
        readableDatabase.rawQuery(
            "SELECT category, SUM(amount) AS total FROM transactions WHERE txn_type = 'DEBIT' GROUP BY category ORDER BY total DESC LIMIT 8",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out += CategoryTotal(c.getString(0) ?: "Uncategorized", c.getDouble(1))
            }
        }
        return out
    }

    fun answerOfflineQuestion(question: String): String {
        val q = question.lowercase()
        val p = computePortfolioSummary()
        val cats = computeTopCategories()
        return when {
            q.contains("net worth") || q.contains("allocation") || q.contains("portfolio") -> {
                val breakdown = if (p.allocation.isEmpty()) "No holdings recorded yet."
                else p.allocation.joinToString("\n") {
                    val unit = if (it.count == 1) "item" else "items"
                    "• ${it.assetType}: ${formatINR(it.currentValue)} (${it.count} $unit)"
                }
                "Local Net Worth: ${formatINR(p.netWorth)}\nInvested: ${formatINR(p.totalInvested)}\nUnrealized P&L: ${formatINR(p.unrealizedPnl)}\n\nAsset Allocation:\n$breakdown"
            }
            q.contains("utilization") || q.contains("credit") || q.contains("card") -> {
                "Credit Card Utilization: ${"%.1f".format(p.utilizationPct)}%\nStatement Due: ${formatINR(p.totalDue)} / ${formatINR(p.totalLimit)} limit."
            }
            q.contains("spend") || q.contains("category") || q.contains("cashflow") -> {
                val top = if (cats.isEmpty()) "No debit transactions recorded yet."
                else cats.take(5).joinToString("\n") { "• ${it.category}: ${formatINR(it.total)}" }
                "Latest Month (${p.cashflowMonth}): In ${formatINR(p.monthlyIncome)} · Out ${formatINR(p.monthlySpend)}\n\nTop Spend Categories:\n$top"
            }
            q.contains("largest") || q.contains("top") -> {
                val best = p.allocation.maxByOrNull { it.currentValue }
                if (best == null) "No holdings recorded yet."
                else {
                    val pct = if (p.netWorth > 0) (best.currentValue / p.netWorth) * 100 else 0.0
                    "${best.assetType} is your largest asset class at ${formatINR(best.currentValue)} (${"%.1f".format(pct)}% of net worth)."
                }
            }
            else -> "Offline Summary — Net Worth: ${formatINR(p.netWorth)} · Latest Cashflow (${p.cashflowMonth}): ${formatINR(p.monthlyIncome - p.monthlySpend)} · Card Utilization: ${"%.1f".format(p.utilizationPct)}%. Pair with Desktop Ollama in Vault tab for natural-language LLM Q&A."
        }
    }

    fun replaceFromCompanionSnapshot(snapshotJson: JSONObject) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            snapshotJson.optJSONArray("holdings")?.let { arr ->
                db.delete("holdings", null, null)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    db.insert(
                        "holdings",
                        null,
                        ContentValues().apply {
                            put("asset_type", o.optString("assetType", "BANK"))
                            put("institution", o.optString("institution", ""))
                            put("name", o.optString("name", ""))
                            put("account_ref", o.optString("accountRef", ""))
                            put("current_value", o.optDouble("currentValue", 0.0))
                            put("invested_value", o.optDouble("investedValue", 0.0))
                            if (!o.isNull("interestRate")) put("interest_rate", o.optDouble("interestRate"))
                            if (!o.isNull("maturityDate")) put("maturity_date", o.optString("maturityDate"))
                            put("source", o.optString("source", "MANUAL"))
                        }
                    )
                }
            }
            snapshotJson.optJSONArray("transactions")?.let { arr ->
                db.delete("transactions", null, null)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val date = o.optString("txn_date", "")
                    val merchant = o.optString("merchant", "Unknown")
                    val amount = o.optDouble("amount", 0.0)
                    val type = o.optString("txn_type", "DEBIT")
                    val src = o.optString("source", "PDF")
                    val hash = VaultCryptoEngine.computeTxnDedupHash(date, merchant, amount, type, src)
                    db.insertWithOnConflict(
                        "transactions",
                        null,
                        ContentValues().apply {
                            put("txn_date", date)
                            put("merchant", merchant)
                            put("description", o.optString("description", ""))
                            put("amount", amount)
                            put("txn_type", type)
                            put("category", o.optString("category", "Uncategorized"))
                            put("source", src)
                            put("dedup_hash", hash)
                        },
                        SQLiteDatabase.CONFLICT_IGNORE
                    )
                }
            }
            snapshotJson.optJSONArray("cards")?.let { arr ->
                db.delete("credit_card_cycles", null, null)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    db.insertWithOnConflict(
                        "credit_card_cycles",
                        null,
                        ContentValues().apply {
                            put("bank_name", o.optString("issuer", "Bank"))
                            put("card_name", o.optString("cardName", "Card **0000"))
                            put("period_ym", o.optString("periodYm", "2026_12"))
                            put("credit_limit", o.optDouble("creditLimit", 0.0))
                            put("statement_due", o.optDouble("statementDue", 0.0))
                            put("minimum_due", 0.0)
                        },
                        SQLiteDatabase.CONFLICT_REPLACE
                    )
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Loads anonymized synthetic demo data for testing & exploration. */
    fun loadAnonymizedDemoData() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("holdings", null, null)
            db.delete("transactions", null, null)
            db.delete("credit_card_cycles", null, null)

            listOf(
                Holding(assetType = "BANK", institution = "SBI", name = "Savings Account XXXX9001", accountRef = "XXXX9001", currentValue = 185400.0, investedValue = 185400.0, source = "BANK_PDF"),
                Holding(assetType = "FD", institution = "HDFC Bank", name = "Fixed Deposit 18M", accountRef = "FD4012", currentValue = 321500.0, investedValue = 300000.0, interestRate = 7.25, maturityDate = "2027-08-15", source = "MANUAL"),
                Holding(assetType = "RD", institution = "IDFC FIRST", name = "Recurring Deposit", accountRef = "RD2108", currentValue = 96000.0, investedValue = 90000.0, interestRate = 7.0, maturityDate = "2027-11-30", source = "BANK_PDF"),
                Holding(assetType = "MF", institution = "CDSL CAS", name = "Index & Flexi-Cap Folios", accountRef = "CAS_MF", currentValue = 684200.0, investedValue = 540000.0, source = "CAS_PDF"),
                Holding(assetType = "STOCK", institution = "NSDL Demat", name = "Bluechip Equity Portfolio", accountRef = "NSDL_EQ", currentValue = 412800.0, investedValue = 345000.0, source = "CAS_PDF"),
            ).forEach { saveHolding(it) }

            val cycles = listOf(
                CreditCardCycle(bankName = "HSBC", cardName = "HSBC Platinum **1234", periodYm = "2026_12", creditLimit = 150000.0, statementDue = 18450.0, minimumDue = 925.0),
                CreditCardCycle(bankName = "HDFC_Bank", cardName = "Tata Neu Card **5678", periodYm = "2026_12", creditLimit = 200000.0, statementDue = 24900.0, minimumDue = 1245.0),
                CreditCardCycle(bankName = "ICICI_Bank", cardName = "Amazon Pay **9012", periodYm = "2026_12", creditLimit = 180000.0, statementDue = 11200.0, minimumDue = 560.0),
            )
            cycles.forEach { cy ->
                db.insertWithOnConflict(
                    "credit_card_cycles",
                    null,
                    ContentValues().apply {
                        put("bank_name", cy.bankName)
                        put("card_name", cy.cardName)
                        put("period_ym", cy.periodYm)
                        put("credit_limit", cy.creditLimit)
                        put("statement_due", cy.statementDue)
                        put("minimum_due", cy.minimumDue)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE
                )
            }

            listOf(
                FinanceTransaction(txnDate = "2026-12-16", merchant = "SWIGGY", description = "Dinner Order", amount = 640.0, txnType = "DEBIT", source = "PDF"),
                FinanceTransaction(txnDate = "2026-12-14", merchant = "BLINKIT", description = "Weekly Groceries", amount = 2210.0, txnType = "DEBIT", source = "PDF"),
                FinanceTransaction(txnDate = "2026-12-10", merchant = "HPCL FUEL STATION", description = "Fuel Refill", amount = 1850.0, txnType = "DEBIT", source = "PDF"),
                FinanceTransaction(txnDate = "2026-12-05", merchant = "ZERODHA SIP", description = "Nifty 50 Index SIP", amount = 25000.0, txnType = "DEBIT", source = "PDF"),
                FinanceTransaction(txnDate = "2026-12-01", merchant = "SALARY CREDIT", description = "Monthly Payroll", amount = 145000.0, txnType = "CREDIT", source = "PDF"),
                FinanceTransaction(txnDate = "2026-11-28", merchant = "AMAZON PAY", description = "Electronics", amount = 6490.0, txnType = "DEBIT", source = "PDF"),
                FinanceTransaction(txnDate = "2026-11-18", merchant = "INDIGO AIRLINES", description = "Flight Booking", amount = 8900.0, txnType = "DEBIT", source = "PDF"),
                FinanceTransaction(txnDate = "2026-11-01", merchant = "SALARY CREDIT", description = "Monthly Payroll", amount = 145000.0, txnType = "CREDIT", source = "PDF"),
                FinanceTransaction(txnDate = "2026-10-20", merchant = "AIRTEL FIBER", description = "Broadband Bill", amount = 1179.0, txnType = "DEBIT", source = "PDF"),
                FinanceTransaction(txnDate = "2026-10-01", merchant = "SALARY CREDIT", description = "Monthly Payroll", amount = 142000.0, txnType = "CREDIT", source = "PDF"),
            ).forEach { insertTransactionIfAbsent(it) }

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun categorize(merchant: String, description: String, txnType: String): String {
        val h = "$merchant $description".uppercase()
        return when {
            txnType.equals("CREDIT", true) && h.contains("SALARY") -> "Salary & Income"
            txnType.equals("CREDIT", true) && h.contains("DIVIDEND") -> "Investment Income"
            txnType.equals("CREDIT", true) && h.contains("INTEREST") -> "Interest Income"
            txnType.equals("CREDIT", true) -> "Other Income"
            h.contains("SWIGGY") || h.contains("ZOMATO") || h.contains("STARBUCKS") -> "Food & Dining"
            h.contains("BLINKIT") || h.contains("ZEPTO") || h.contains("DMART") -> "Groceries"
            h.contains("UBER") || h.contains("OLA") || h.contains("METRO") -> "Transport"
            h.contains("HPCL") || h.contains("BPCL") || h.contains("IOCL") -> "Fuel"
            h.contains("AMAZON") || h.contains("FLIPKART") || h.contains("MYNTRA") -> "Shopping"
            h.contains("NETFLIX") || h.contains("SPOTIFY") -> "Subscriptions"
            h.contains("AIRTEL") || h.contains("JIO") || h.contains("BESCOM") -> "Utilities & Telecom"
            h.contains("INDIGO") || h.contains("MAKEMYTRIP") -> "Travel"
            h.contains("ZERODHA") || h.contains("GROWW") -> "Investments"
            else -> "Uncategorized"
        }
    }

    companion object {
        private const val DB_NAME = "finvault_mobile.db"
        private const val DB_VERSION = 1
    }
}
