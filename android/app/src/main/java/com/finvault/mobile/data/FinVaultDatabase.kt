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
                bank_name TEXT DEFAULT '',
                source_label TEXT DEFAULT '',
                is_credit_card INTEGER NOT NULL DEFAULT 0,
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
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS gold_holdings (
                id INTEGER PRIMARY KEY,
                person_name TEXT NOT NULL,
                purchase_date TEXT NOT NULL,
                purchase_weight_grams REAL NOT NULL DEFAULT 0,
                purity TEXT NOT NULL DEFAULT '24K',
                transaction_type TEXT NOT NULL DEFAULT 'BUY',
                item_description TEXT,
                purchase_amount REAL NOT NULL DEFAULT 0,
                current_value REAL NOT NULL DEFAULT 0,
                profit_loss REAL NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS budget_plans (
                month_key TEXT PRIMARY KEY,
                monthly_income REAL NOT NULL DEFAULT 0,
                needs_target REAL NOT NULL DEFAULT 0,
                wants_target REAL NOT NULL DEFAULT 0,
                investments_target REAL NOT NULL DEFAULT 0,
                needs_spent REAL NOT NULL DEFAULT 0,
                wants_spent REAL NOT NULL DEFAULT 0,
                investments_spent REAL NOT NULL DEFAULT 0,
                cash_balance REAL NOT NULL DEFAULT 0,
                source TEXT NOT NULL DEFAULT 'MANUAL'
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS sync_meta (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                last_synced_at TEXT,
                account_email TEXT,
                account_display_name TEXT
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS insights_cache (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                portfolio_insights_json TEXT,
                budget_insights_json TEXT
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
        if (oldVersion < 2) {
            purgeLegacyDemoData(db)
        }
        if (oldVersion < 4) {
            runCatching { db.execSQL("ALTER TABLE transactions ADD COLUMN bank_name TEXT DEFAULT ''") }
            runCatching { db.execSQL("ALTER TABLE transactions ADD COLUMN source_label TEXT DEFAULT ''") }
            runCatching { db.execSQL("ALTER TABLE transactions ADD COLUMN is_credit_card INTEGER NOT NULL DEFAULT 0") }
        }
    }

    /** Removes only the old synthetic demo rows introduced in v0.2.0; preserves real synced/manual data and vault secrets. */
    private fun purgeLegacyDemoData(db: SQLiteDatabase) {
        runCatching {
            db.delete(
                "holdings",
                "account_ref IN ('XXXX9001','FD4012','RD2108','CAS_MF','NSDL_EQ') " +
                    "AND name IN ('Savings Account XXXX9001','Fixed Deposit 18M','Recurring Deposit','Index & Flexi-Cap Folios','Bluechip Equity Portfolio')",
                null
            )
            db.delete(
                "credit_card_cycles",
                "card_name IN ('HSBC Platinum **1234','Tata Neu Card **5678','Amazon Pay **9012') AND period_ym = '2026_12'",
                null
            )
            db.delete(
                "transactions",
                "(merchant='SWIGGY' AND txn_date='2026-12-16' AND amount=640.0) " +
                    "OR (merchant='BLINKIT' AND txn_date='2026-12-14' AND amount=2210.0) " +
                    "OR (merchant='HPCL FUEL STATION' AND txn_date='2026-12-10' AND amount=1850.0) " +
                    "OR (merchant='ZERODHA SIP' AND txn_date='2026-12-05' AND amount=25000.0) " +
                    "OR (merchant='SALARY CREDIT' AND description='Monthly Payroll' AND txn_date IN ('2026-12-01','2026-11-01','2026-10-01')) " +
                    "OR (merchant='AMAZON PAY' AND txn_date='2026-11-28' AND amount=6490.0) " +
                    "OR (merchant='INDIGO AIRLINES' AND txn_date='2026-11-18' AND amount=8900.0) " +
                    "OR (merchant='AIRTEL FIBER' AND txn_date='2026-10-20' AND amount=1179.0)",
                null
            )
        }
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

    /** Lists non-secret metadata headers without decrypting or caching any key in RAM. */
    fun listSecretHeaders(): List<VaultSecretSummary> {
        val out = mutableListOf<VaultSecretSummary>()
        readableDatabase.rawQuery(
            "SELECT id, label, bank_name, product_name FROM vault_secrets ORDER BY label",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out += VaultSecretSummary(
                    id = c.getLong(0),
                    label = c.getString(1) ?: "",
                    bankName = c.getString(2) ?: "",
                    productName = c.getString(3) ?: "",
                    maskedPreview = "Encrypted — tap eye to reveal",
                )
            }
        }
        return out
    }

    fun hasSecretByLabel(label: String): Boolean {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM vault_secrets WHERE UPPER(label) = UPPER(?)",
            arrayOf(label.trim())
        ).use { c ->
            return c.moveToFirst() && c.getInt(0) > 0
        }
    }

    /** Decrypts one secret strictly on-demand; zeroizes the derived key immediately. */
    fun decryptSecretByLabelOnce(passphrase: String, label: String): JSONObject? {
        val cfg = loadVaultConfig() ?: throw IllegalStateException("Vault is not initialized yet. Sync with Mac first or create a passphrase.")
        readableDatabase.rawQuery(
            "SELECT encrypted_payload, iv_b64 FROM vault_secrets WHERE UPPER(label) = UPPER(?)",
            arrayOf(label.trim())
        ).use { c ->
            if (!c.moveToFirst()) return null
            val plain = crypto.decryptOnce(passphrase, cfg, c.getString(0), c.getString(1))
            return JSONObject(plain)
        }
    }

    /** Encrypts and stores one secret strictly on-demand; initializes vault if needed, zeroizes key immediately. */
    fun upsertSecretOnce(passphrase: String, label: String, bankName: String, productName: String, jsonObject: JSONObject) {
        var cfg = loadVaultConfig()
        if (cfg == null) {
            cfg = crypto.createConfigStateless(passphrase)
            writableDatabase.insertOrThrow(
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
        }
        val enc = crypto.encryptOnce(passphrase, cfg, jsonObject.toString())
        val cv = ContentValues().apply {
            put("label", label.trim())
            put("bank_name", bankName.trim())
            put("product_name", productName.trim())
            put("encrypted_payload", enc.cipherB64)
            put("iv_b64", enc.ivB64)
        }
        writableDatabase.insertWithOnConflict("vault_secrets", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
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

    /**
     * Imports a synced `fvault-v1` encrypted bundle from Mac Wi-Fi sync.
     * Preserves the active unlocked RAM key when the vault salt/verifier already match.
     */
    fun importSyncedVaultBundle(root: JSONObject): Int {
        val format = root.optString("format", "fvault-v1")
        if (format != "fvault-v1") return 0
        val cfg = VaultCryptoEngine.VaultConfigData(
            kdfAlgorithm = root.getString("kdf_algorithm"),
            kdfIterations = root.getInt("kdf_iterations"),
            saltB64 = root.getString("salt_b64"),
            verifierCipherB64 = root.getString("verifier_cipher_b64"),
            verifierIvB64 = root.getString("verifier_iv_b64"),
        )
        crypto.validateConfig(cfg)
        val existing = loadVaultConfig()
        val sameMaster = existing != null &&
            existing.saltB64 == cfg.saltB64 &&
            existing.verifierCipherB64 == cfg.verifierCipherB64 &&
            existing.kdfIterations == cfg.kdfIterations

        val secrets = root.optJSONArray("secrets") ?: JSONArray()
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (!sameMaster) {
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
            }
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
        if (!sameMaster) {
            crypto.lock()
        }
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
            "SELECT id, txn_date, merchant, description, amount, txn_type, category, source, COALESCE(bank_name,''), COALESCE(source_label,''), COALESCE(is_credit_card,0) FROM transactions $where ORDER BY txn_date DESC, id DESC LIMIT 5000",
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
                    bankName = c.getString(8) ?: "",
                    sourceLabel = c.getString(9) ?: "",
                    isCreditCard = c.getInt(10) != 0,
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
                            put("bank_name", o.optString("bank_name", ""))
                            put("source_label", o.optString("source_label", ""))
                            put("is_credit_card", if (o.optBoolean("is_credit_card", false)) 1 else 0)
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
            snapshotJson.optJSONArray("goldHoldings")?.let { arr ->
                db.delete("gold_holdings", null, null)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    db.insertWithOnConflict(
                        "gold_holdings",
                        null,
                        ContentValues().apply {
                            if (o.has("id") && !o.isNull("id")) put("id", o.optLong("id"))
                            put("person_name", o.optString("personName", "Owner"))
                            put("purchase_date", o.optString("purchaseDate", ""))
                            put("purchase_weight_grams", o.optDouble("purchaseWeightGrams", 0.0))
                            put("purity", o.optString("purity", "24K"))
                            put("transaction_type", o.optString("transactionType", "BUY"))
                            put("item_description", o.optString("itemDescription", ""))
                            put("purchase_amount", o.optDouble("purchaseAmount", 0.0))
                            put("current_value", o.optDouble("currentValue", 0.0))
                            put("profit_loss", o.optDouble("profitLoss", 0.0))
                        },
                        SQLiteDatabase.CONFLICT_REPLACE
                    )
                }
            }
            snapshotJson.optJSONArray("budgetPlans")?.let { arr ->
                db.delete("budget_plans", null, null)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    db.insertWithOnConflict(
                        "budget_plans",
                        null,
                        ContentValues().apply {
                            put("month_key", o.optString("month_key", ""))
                            put("monthly_income", o.optDouble("monthly_income", 0.0))
                            put("needs_target", o.optDouble("needs_target", 0.0))
                            put("wants_target", o.optDouble("wants_target", 0.0))
                            put("investments_target", o.optDouble("investments_target", 0.0))
                            put("needs_spent", o.optDouble("needs_spent", 0.0))
                            put("wants_spent", o.optDouble("wants_spent", 0.0))
                            put("investments_spent", o.optDouble("investments_spent", 0.0))
                            put("cash_balance", o.optDouble("cash_balance", 0.0))
                            put("source", o.optString("source", "MANUAL"))
                        },
                        SQLiteDatabase.CONFLICT_REPLACE
                    )
                }
            }
            val account = snapshotJson.optJSONObject("account")
            val syncedAt = snapshotJson.optString("syncedAt", "")
            db.insertWithOnConflict(
                "sync_meta",
                null,
                ContentValues().apply {
                    put("id", 1)
                    put("last_synced_at", syncedAt)
                    put("account_email", account?.optString("email")?.ifBlank { account.optString("username") } ?: "")
                    put("account_display_name", account?.optString("displayName") ?: "")
                },
                SQLiteDatabase.CONFLICT_REPLACE
            )
            val pIns = snapshotJson.optJSONObject("portfolioInsights")?.toString()
            val bIns = snapshotJson.optJSONObject("budgetInsights")?.toString()
            if (pIns != null || bIns != null) {
                db.insertWithOnConflict(
                    "insights_cache",
                    null,
                    ContentValues().apply {
                        put("id", 1)
                        put("portfolio_insights_json", pIns ?: "")
                        put("budget_insights_json", bIns ?: "")
                    },
                    SQLiteDatabase.CONFLICT_REPLACE
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun listGoldHoldings(): List<GoldHoldingSummary> {
        val out = mutableListOf<GoldHoldingSummary>()
        readableDatabase.rawQuery(
            "SELECT id, person_name, purchase_date, purchase_weight_grams, purity, transaction_type, item_description, purchase_amount, current_value, profit_loss FROM gold_holdings ORDER BY purchase_date DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out += GoldHoldingSummary(
                    id = c.getLong(0),
                    personName = c.getString(1) ?: "Owner",
                    purchaseDate = c.getString(2) ?: "",
                    purchaseWeightGrams = c.getDouble(3),
                    purity = c.getString(4) ?: "24K",
                    transactionType = c.getString(5) ?: "BUY",
                    itemDescription = c.getString(6) ?: "",
                    purchaseAmount = c.getDouble(7),
                    currentValue = c.getDouble(8),
                    profitLoss = c.getDouble(9),
                )
            }
        }
        return out
    }

    fun listBudgetPlans(): List<BudgetPlanSummary> {
        val out = mutableListOf<BudgetPlanSummary>()
        readableDatabase.rawQuery(
            "SELECT month_key, monthly_income, needs_target, wants_target, investments_target, needs_spent, wants_spent, investments_spent, cash_balance, source FROM budget_plans ORDER BY month_key DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out += BudgetPlanSummary(
                    monthKey = c.getString(0) ?: "",
                    monthlyIncome = c.getDouble(1),
                    needsTarget = c.getDouble(2),
                    wantsTarget = c.getDouble(3),
                    investmentsTarget = c.getDouble(4),
                    needsSpent = c.getDouble(5),
                    wantsSpent = c.getDouble(6),
                    investmentsSpent = c.getDouble(7),
                    cashBalance = c.getDouble(8),
                    source = c.getString(9) ?: "MANUAL",
                )
            }
        }
        return out
    }

    fun getLastSyncMeta(): SyncMeta {
        readableDatabase.rawQuery(
            "SELECT last_synced_at, account_email, account_display_name FROM sync_meta WHERE id = 1",
            null
        ).use { c ->
            if (!c.moveToFirst()) return SyncMeta()
            return SyncMeta(
                lastSyncedAt = c.getString(0) ?: "",
                accountEmail = c.getString(1) ?: "",
                accountDisplayName = c.getString(2) ?: "",
            )
        }
    }

    fun loadSyncedInsights(): SyncedInsights {
        var pRaw = ""
        var bRaw = ""
        runCatching {
            readableDatabase.rawQuery(
                "SELECT portfolio_insights_json, budget_insights_json FROM insights_cache WHERE id = 1",
                null
            ).use { c ->
                if (c.moveToFirst()) {
                    pRaw = c.getString(0) ?: ""
                    bRaw = c.getString(1) ?: ""
                }
            }
        }
        var pSummary = ""
        val pSuggestions = mutableListOf<InsightItem>()
        val pAnomalies = mutableListOf<InsightItem>()
        if (pRaw.isNotBlank()) {
            runCatching {
                val obj = JSONObject(pRaw)
                pSummary = obj.optString("summary_text", "")
                obj.optString("suggestions_json", "").takeIf { it.isNotBlank() }?.let { rawArr ->
                    val arr = JSONArray(rawArr)
                    for (i in 0 until arr.length()) {
                        val it = arr.optJSONObject(i) ?: continue
                        val title = it.optString("title", "")
                        if (title.isNotBlank()) {
                            pSuggestions += InsightItem(title, it.optString("detail", ""), it.optString("priority", "info"))
                        }
                    }
                }
                obj.optString("anomalies_json", "").takeIf { it.isNotBlank() }?.let { rawArr ->
                    val arr = JSONArray(rawArr)
                    for (i in 0 until arr.length()) {
                        val it = arr.optJSONObject(i) ?: continue
                        val title = it.optString("title", "")
                        if (title.isNotBlank()) {
                            pAnomalies += InsightItem(title, it.optString("detail", ""), it.optString("severity", "low"))
                        }
                    }
                }
            }
        }
        var bScore = -1
        var bSummary = ""
        val bRecs = mutableListOf<InsightItem>()
        if (bRaw.isNotBlank()) {
            runCatching {
                val obj = JSONObject(bRaw)
                if (obj.has("healthScore") && !obj.isNull("healthScore")) {
                    bScore = obj.optInt("healthScore", -1)
                }
                bSummary = obj.optString("summary", obj.optString("headline", ""))
                val arr = obj.optJSONArray("recommendations")
                    ?: obj.optJSONArray("actions")
                    ?: obj.optJSONArray("insights")
                if (arr != null) {
                    for (i in 0 until minOf(arr.length(), 6)) {
                        val el = arr.opt(i)
                        if (el is JSONObject) {
                            val title = el.optString("title", el.optString("label", ""))
                            val detail = el.optString("detail", el.optString("message", el.optString("action", "")))
                            if (title.isNotBlank() || detail.isNotBlank()) {
                                bRecs += InsightItem(title.ifBlank { "Tip" }, detail, el.optString("priority", el.optString("severity", "info")))
                            }
                        } else if (el is String && el.isNotBlank()) {
                            bRecs += InsightItem("Insight", el, "info")
                        }
                    }
                }
            }
        }
        return SyncedInsights(
            portfolioSummary = pSummary,
            portfolioSuggestions = pSuggestions,
            portfolioAnomalies = pAnomalies,
            budgetHealthScore = bScore,
            budgetSummary = bSummary,
            budgetRecommendations = bRecs,
        )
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
        private const val DB_VERSION = 5
    }
}
