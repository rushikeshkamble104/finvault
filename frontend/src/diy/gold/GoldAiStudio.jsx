import React, { useEffect, useState } from 'react';
import {
  Sparkles,
  FileText,
  Download,
  Copy,
  Check,
  Upload,
  FileSpreadsheet,
  ShieldCheck,
  AlertTriangle,
  BookOpen,
} from 'lucide-react';
import { API_BASE_URL } from '../apiBridge';
import { apiRequest } from '../apiBridge';
import { downloadBlobFile } from '../utils/fileDownload';

async function readErrorMessage(response) {
  const text = await response.text();
  if (!text) return `Request failed (HTTP ${response.status}).`;
  try {
    const parsed = JSON.parse(text);
    return parsed.error || parsed.message || text;
  } catch {
    return text;
  }
}

function downloadBlob(blob, filename) {
  return downloadBlobFile(blob, filename, blob.type);
}

const formatInr = (value) => {
  if (value === null || value === undefined || value === '') return '—';
  const n = Number(value);
  return Number.isFinite(n)
    ? new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 2 }).format(n)
    : '—';
};

export default function GoldAiStudio({ defaultOwnerName, userId, onImportWorkbookFile }) {
  const [activeTab, setActiveTab] = useState('pdf');
  const [selectedFiles, setSelectedFiles] = useState([]);
  const [pdfPassword, setPdfPassword] = useState('');
  const [ownerName, setOwnerName] = useState(defaultOwnerName || '');
  const [geminiApiKey, setGeminiApiKey] = useState('');
  const [analyzing, setAnalyzing] = useState(false);
  const [analysis, setAnalysis] = useState(null);

  const [pastedJson, setPastedJson] = useState('');
  const [jsonAudit, setJsonAudit] = useState(null);
  const [auditingJson, setAuditingJson] = useState(false);
  const [generatingExcel, setGeneratingExcel] = useState(false);

  const [skillsPack, setSkillsPack] = useState(null);
  const [loadingSkills, setLoadingSkills] = useState(false);
  const [copiedKey, setCopiedKey] = useState('');
  const [studioStatus, setStudioStatus] = useState({ state: 'idle', message: '' });

  useEffect(() => {
    if (defaultOwnerName && !ownerName) {
      setOwnerName(defaultOwnerName);
    }
  }, [defaultOwnerName, ownerName]);

  const loadSkillsPack = async () => {
    if (skillsPack) return;
    try {
      setLoadingSkills(true);
      const response = await apiRequest(`${API_BASE_URL}/gold/skills`);
      if (response.ok) {
        setSkillsPack(await response.json());
      }
    } catch {
      // Ignore transient error; user can retry
    } finally {
      setLoadingSkills(false);
    }
  };

  useEffect(() => {
    if (activeTab === 'skills') {
      loadSkillsPack();
    }
  }, [activeTab]);

  const copyText = async (key, text, label) => {
    if (!text) return;
    try {
      await navigator.clipboard.writeText(text);
      setCopiedKey(key);
      setStudioStatus({ state: 'ok', message: `${label} copied to clipboard.` });
      setTimeout(() => setCopiedKey(''), 2200);
    } catch {
      setStudioStatus({ state: 'error', message: 'Clipboard copy blocked by browser.' });
    }
  };

  const handleAnalyzePdf = async (event) => {
    event.preventDefault();
    if (!selectedFiles.length) {
      setStudioStatus({ state: 'error', message: 'Select a gold receipt PDF or image(s) (.pdf, .jpg, .png, .webp, .heic) first.' });
      return;
    }
    try {
      setAnalyzing(true);
      setStudioStatus({ state: 'loading', message: `Analyzing ${selectedFiles.length} file(s) and running zero-tolerance audit…` });
      const formData = new FormData();
      selectedFiles.forEach((f) => formData.append('files', f));
      if (pdfPassword) formData.append('password', pdfPassword);
      if (ownerName.trim()) formData.append('ownerName', ownerName.trim());

      const headers = {};
      if (geminiApiKey.trim()) {
        headers['X-Gemini-Api-Key'] = geminiApiKey.trim();
      }

      const response = await apiRequest(`${API_BASE_URL}/gold/ai-analyze-pdf`, {
        method: 'POST',
        headers,
        body: formData,
      });
      if (!response.ok) throw new Error(await readErrorMessage(response));
      const data = await response.json();
      setAnalysis(data);
      if (data.rows?.length) {
        setPastedJson(JSON.stringify({ rows: data.rows, excludedOrReview: data.excludedOrReview || [] }, null, 2));
        setJsonAudit({
          success: data.excelReady,
          rows: data.rows,
          blockingErrors: data.blockingErrors || [],
          warnings: data.warnings || [],
        });
      }
      setStudioStatus({
        state: data.blockingErrors?.length ? 'error' : 'ok',
        message: data.aiProviderUsed
          ? `Analyzed ${data.pageCount} page(s)/image(s) via ${data.aiProviderUsed.toUpperCase()} (${data.rows?.length || 0} row(s) extracted).`
          : `Prepared ${data.pageCount} page(s)/image(s). Add a Gemini key above or copy the ready prompt into Gemini/ChatGPT and paste JSON in the next tab.`,
      });
    } catch (error) {
      setStudioStatus({ state: 'error', message: error.message || 'Could not analyze uploaded receipt(s).' });
    } finally {
      setAnalyzing(false);
    }
  };

  const handleAuditJson = async () => {
    if (!pastedJson.trim()) {
      setStudioStatus({ state: 'error', message: 'Paste JSON extracted by Gemini or ChatGPT first.' });
      return;
    }
    try {
      setAuditingJson(true);
      setStudioStatus({ state: 'loading', message: 'Running zero-tolerance arithmetic & schema checks…' });
      const response = await apiRequest(`${API_BASE_URL}/gold/ai-audit-json`, {
        method: 'POST',
        body: JSON.stringify({ json: pastedJson, ownerName: ownerName.trim() }),
      });
      const data = await response.json();
      if (!response.ok && !data.rows) throw new Error(data.error || 'JSON audit failed.');
      setJsonAudit(data);
      setStudioStatus({
        state: data.blockingErrors?.length ? 'error' : 'ok',
        message: data.blockingErrors?.length
          ? `${data.blockingErrors.length} arithmetic/schema error(s) blocked generation.`
          : `Verified ${data.rows?.length || 0} row(s) with zero arithmetic discrepancies. Ready to build Excel or import.`,
      });
    } catch (error) {
      setStudioStatus({ state: 'error', message: error.message || 'Invalid JSON payload.' });
    } finally {
      setAuditingJson(false);
    }
  };

  const buildExcelBlob = async (rowsPayload) => {
    const body = typeof rowsPayload === 'string'
      ? { json: rowsPayload, ownerName: ownerName.trim() }
      : { rows: rowsPayload.rows, excludedOrReview: rowsPayload.excludedOrReview || [], ownerName: ownerName.trim() };
    const response = await apiRequest(`${API_BASE_URL}/gold/ai-generate-excel`, {
      method: 'POST',
      body: JSON.stringify(body),
    });
    if (!response.ok) throw new Error(await readErrorMessage(response));
    return await response.blob();
  };

  const handleDownloadGeneratedExcel = async (rowsPayload) => {
    try {
      setGeneratingExcel(true);
      setStudioStatus({ state: 'loading', message: 'Generating and self-verifying .xlsx workbook…' });
      const blob = await buildExcelBlob(rowsPayload);
      downloadBlob(blob, 'gold_ai_verified.xlsx');
      setStudioStatus({ state: 'ok', message: 'Verified Excel workbook downloaded (`gold_ai_verified.xlsx`).' });
    } catch (error) {
      setStudioStatus({ state: 'error', message: error.message || 'Could not build Excel file.' });
    } finally {
      setGeneratingExcel(false);
    }
  };

  const handleDirectImportToVault = async (rowsPayload) => {
    if (!userId) {
      setStudioStatus({ state: 'error', message: 'Sign in with a registered account before importing.' });
      return;
    }
    try {
      setGeneratingExcel(true);
      setStudioStatus({ state: 'loading', message: 'Building verified workbook & encrypting rows into your Gold Vault…' });
      const blob = await buildExcelBlob(rowsPayload);
      const excelFile = new File([blob], 'gold_ai_verified.xlsx', {
        type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
      });
      const importRes = await onImportWorkbookFile?.(excelFile);
      if (!importRes || importRes.ok === false) {
        setStudioStatus({ state: 'error', message: importRes?.error || 'Direct import failed. No holdings were changed.' });
        return;
      }
      setStudioStatus({ state: 'ok', message: 'Verified BUY/SELL rows imported into your Gold Inventory!' });
    } catch (error) {
      setStudioStatus({ state: 'error', message: error.message || 'Direct import failed.' });
    } finally {
      setGeneratingExcel(false);
    }
  };

  const handleDownloadSkillBundle = async () => {
    try {
      setStudioStatus({ state: 'loading', message: 'Packaging repository skills and Excel template…' });
      const response = await apiRequest(`${API_BASE_URL}/gold/skills/bundle`);
      if (!response.ok) throw new Error(await readErrorMessage(response));
      const blob = await response.blob();
      downloadBlob(blob, 'gold-inventory-from-pdf-skills.zip');
      setStudioStatus({ state: 'ok', message: 'Skill bundle (`gold-inventory-from-pdf-skills.zip`) downloaded.' });
    } catch (error) {
      setStudioStatus({ state: 'error', message: error.message || 'Could not download skill bundle.' });
    }
  };

  const handleDownloadSkillMd = () => {
    if (!skillsPack?.skillMd) return;
    downloadBlob(new Blob([skillsPack.skillMd], { type: 'text/markdown;charset=utf-8' }), 'SKILL.md');
    setStudioStatus({ state: 'ok', message: 'Downloaded `SKILL.md`.' });
  };

  const activeAudit = activeTab === 'json' ? jsonAudit : analysis;

  return (
    <section className="gold-ai-studio" aria-label="AI PDF Analyser and Gemini or ChatGPT Skills">
      <div className="gold-ai-studio-header">
        <div>
          <span className="gold-section-kicker">AI PDF &amp; IMAGE ANALYSER · ZERO-TOLERANCE RECONCILIATION</span>
          <h2>Extract BUY &amp; SELL Gold PDFs or Photos with Gemini / ChatGPT Skills</h2>
          <p>
            Upload receipt PDFs or photos (JPG, PNG, WEBP, HEIC) directly via Gemini or run our official repository skill inside Google Gemini Gems or ChatGPT Custom GPT to produce tightly verified Excel workbooks.
          </p>
        </div>
        <div className="gold-ai-tabs" role="tablist">
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'pdf'}
            className={`gold-ai-tab ${activeTab === 'pdf' ? 'active' : ''}`}
            onClick={() => setActiveTab('pdf')}
          >
            <FileText size={15} />
            PDF / Image Analyser
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'json'}
            className={`gold-ai-tab ${activeTab === 'json' ? 'active' : ''}`}
            onClick={() => setActiveTab('json')}
          >
            <FileSpreadsheet size={15} />
            Paste AI JSON → Excel
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'skills'}
            className={`gold-ai-tab ${activeTab === 'skills' ? 'active' : ''}`}
            onClick={() => setActiveTab('skills')}
          >
            <BookOpen size={15} />
            Download Skills &amp; Setup Guide
          </button>
        </div>
      </div>

      {studioStatus.state !== 'idle' && (
        <div className={`gold-inventory-status ${studioStatus.state}`} role={studioStatus.state === 'error' ? 'alert' : 'status'}>
          {studioStatus.message}
        </div>
      )}

      {/* TAB 1: DIRECT PDF ANALYSER */}
      {activeTab === 'pdf' && (
        <div className="gold-ai-panel">
          <form onSubmit={handleAnalyzePdf} className="gold-ai-form-grid">
            <label className="gold-ai-field">
              <span>Gold Receipt PDF or Image(s) *</span>
              <input
                type="file"
                multiple
                accept=".pdf,.png,.jpg,.jpeg,.webp,.heic,.heif,application/pdf,image/png,image/jpeg,image/webp,image/heic,image/heif"
                onChange={(e) => {
                  const picked = Array.from(e.target.files || []);
                  setSelectedFiles(picked);
                  setAnalysis(null);
                  setStudioStatus({ state: 'idle', message: '' });
                }}
              />
              {selectedFiles.length > 0 && (
                <div style={{ display: 'flex', flexWrap: 'wrap', gap: '0.35rem', marginTop: '0.4rem' }}>
                  {selectedFiles.map((f, idx) => (
                    <span
                      key={`${f.name}-${idx}`}
                      style={{
                        display: 'inline-flex',
                        alignItems: 'center',
                        gap: '0.35rem',
                        fontSize: '0.72rem',
                        padding: '0.2rem 0.5rem',
                        borderRadius: '999px',
                        border: '1px solid var(--gold-border)',
                        background: 'var(--gold-surface-soft)',
                      }}
                    >
                      <span>{f.name} ({Math.max(1, Math.round(f.size / 1024))} KB)</span>
                      <button
                        type="button"
                        aria-label={`Remove ${f.name}`}
                        onClick={() => setSelectedFiles((prev) => prev.filter((_, i) => i !== idx))}
                        style={{ background: 'none', border: 'none', color: 'inherit', cursor: 'pointer', padding: 0, lineHeight: 1 }}
                      >
                        ×
                      </button>
                    </span>
                  ))}
                </div>
              )}
            </label>
            <label className="gold-ai-field">
              <span>Default Owner Name</span>
              <input
                type="text"
                value={ownerName}
                onChange={(e) => setOwnerName(e.target.value)}
                placeholder="e.g. Rushikesh Kamble"
              />
            </label>
            <label className="gold-ai-field">
              <span>PDF Password (if locked)</span>
              <input
                type="password"
                value={pdfPassword}
                onChange={(e) => setPdfPassword(e.target.value)}
                placeholder="Optional"
              />
            </label>
            <label className="gold-ai-field">
              <span>Gemini API Key (optional · session only)</span>
              <input
                type="password"
                value={geminiApiKey}
                onChange={(e) => setGeminiApiKey(e.target.value)}
                placeholder="Uses server key if blank"
              />
            </label>
            <div className="gold-ai-actions-row">
              <button type="submit" className="gold-btn gold-btn-gold" disabled={!selectedFiles.length || analyzing}>
                <Sparkles size={15} />
                {analyzing ? 'Analyzing…' : 'Analyze PDF / Images'}
              </button>
              {analysis?.promptForExternalAi && (
                <button
                  type="button"
                  className="gold-btn"
                  onClick={() => copyText('prompt', analysis.promptForExternalAi, 'Gemini/ChatGPT prompt + extracted text')}
                >
                  {copiedKey === 'prompt' ? <Check size={15} /> : <Copy size={15} />}
                  Copy Prompt + Extracted Text for Gemini / ChatGPT
                </button>
              )}
            </div>
          </form>

          {analysis && (
            <div className="gold-ai-summary-strip">
              <span><strong>File:</strong> {analysis.filename}</span>
              <span><strong>Pages:</strong> {analysis.pageCount} ({analysis.scannedPageCount} likely scanned)</span>
              <span><strong>AI Mode:</strong> {analysis.aiProviderUsed ? analysis.aiProviderUsed.toUpperCase() : 'Prompt ready for Gemini / ChatGPT'}</span>
            </div>
          )}

          {analysis?.warnings?.length > 0 && (
            <div className="gold-ai-alert warning">
              <AlertTriangle size={16} />
              <div>{analysis.warnings.map((w, i) => <div key={i}>{w}</div>)}</div>
            </div>
          )}

          {analysis?.aiError && (
            <div className="gold-ai-alert error">
              <AlertTriangle size={16} />
              <div>{analysis.aiError}</div>
            </div>
          )}
        </div>
      )}

      {/* TAB 2: PASTE AI JSON -> VALIDATED EXCEL / DIRECT IMPORT */}
      {activeTab === 'json' && (
        <div className="gold-ai-panel">
          <div className="gold-ai-field">
            <span>Paste Verified JSON from Gemini Gem / ChatGPT Custom GPT (supports both BUY &amp; SELL)</span>
            <textarea
              rows={7}
              value={pastedJson}
              onChange={(e) => {
                setPastedJson(e.target.value);
                setJsonAudit(null);
              }}
              placeholder='Paste {"rows": [ { "transactionType": "BUY", "personName": "...", ... } ]} returned by your Gemini Gem or ChatGPT Custom GPT'
            />
          </div>
          <div className="gold-ai-actions-row">
            <button type="button" className="gold-btn" onClick={handleAuditJson} disabled={!pastedJson.trim() || auditingJson}>
              <ShieldCheck size={15} />
              {auditingJson ? 'Auditing…' : 'Audit Math & Schema'}
            </button>
            <button
              type="button"
              className="gold-btn"
              onClick={() => handleDownloadGeneratedExcel(pastedJson)}
              disabled={!pastedJson.trim() || generatingExcel}
            >
              <Download size={15} />
              {generatingExcel ? 'Building…' : 'Build & Download .xlsx'}
            </button>
            <button
              type="button"
              className="gold-btn gold-btn-gold"
              onClick={() => handleDirectImportToVault(pastedJson)}
              disabled={!userId || !pastedJson.trim() || generatingExcel}
            >
              <Upload size={15} />
              Validate &amp; Import to Vault
            </button>
          </div>
        </div>
      )}

      {/* SHARED AUDITED PREVIEW TABLE */}
      {(activeTab === 'pdf' || activeTab === 'json') && activeAudit?.rows?.length > 0 && (
        <div className="gold-ai-preview">
          <div className="gold-ai-preview-head">
            <h3>Audited BUY / SELL Rows ({activeAudit.rows.length})</h3>
            <div className="gold-ai-actions-row">
              <button
                type="button"
                className="gold-btn"
                onClick={() => handleDownloadGeneratedExcel({ rows: activeAudit.rows, excludedOrReview: analysis?.excludedOrReview || [] })}
                disabled={Boolean(activeAudit.blockingErrors?.length) || generatingExcel}
              >
                <Download size={15} />
                Download Verified .xlsx
              </button>
              <button
                type="button"
                className="gold-btn gold-btn-gold"
                onClick={() => handleDirectImportToVault({ rows: activeAudit.rows, excludedOrReview: analysis?.excludedOrReview || [] })}
                disabled={!userId || Boolean(activeAudit.blockingErrors?.length) || generatingExcel}
              >
                <Upload size={15} />
                Import Directly into Vault
              </button>
            </div>
          </div>

          {activeAudit.blockingErrors?.length > 0 && (
            <div className="gold-ai-alert error">
              <AlertTriangle size={16} />
              <div>
                <strong>Zero-Tolerance Audit Blocked Export:</strong>
                {activeAudit.blockingErrors.map((err, i) => <div key={i}>{err}</div>)}
              </div>
            </div>
          )}

          <div className="gold-table-wrap">
            <table className="gold-table">
              <thead>
                <tr>
                  <th>Side</th>
                  <th>Date</th>
                  <th>Item</th>
                  <th>Purity</th>
                  <th>Net Wt.</th>
                  <th>Rate/g</th>
                  <th>Gold Basis</th>
                  <th>GST</th>
                  <th>Receipt Ref</th>
                  <th>Audit</th>
                </tr>
              </thead>
              <tbody>
                {activeAudit.rows.map((row) => (
                  <tr key={`${row.receiptNumber}-${row.sourcePageNumber}-${row.sourceLineNumber}`}>
                    <td>
                      <span className={`gold-txn-badge ${(row.transactionType || 'BUY').toLowerCase()}`}>
                        {row.transactionType || 'BUY'}
                      </span>
                    </td>
                    <td>{row.purchaseDate}</td>
                    <td>{row.itemDescription}</td>
                    <td>{row.purity}</td>
                    <td>{row.weightGrams} g</td>
                    <td>{formatInr(row.pricePerGramInr)}</td>
                    <td>{formatInr(row.purchaseAmountInr)}</td>
                    <td>{formatInr(row.gstAmountInr)}</td>
                    <td>{row.receiptNumber} (p.{row.sourcePageNumber} #{row.sourceLineNumber})</td>
                    <td>
                      {row.auditStatus === 'reconciled' ? (
                        <span className="gold-row-badge imported">reconciled</span>
                      ) : (
                        <span className="gold-row-badge error" title={(row.auditErrors || []).join('; ')}>error</span>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {/* TAB 3: SKILLS DOWNLOAD & GEMINI / CHATGPT GUIDE */}
      {activeTab === 'skills' && (
        <div className="gold-ai-panel space-y-4">
          <div className="gold-ai-actions-row">
            <button type="button" className="gold-btn gold-btn-gold" onClick={handleDownloadSkillBundle}>
              <Download size={15} />
              Download Skill Bundle (.zip)
            </button>
            <button type="button" className="gold-btn" onClick={handleDownloadSkillMd} disabled={!skillsPack?.skillMd}>
              <Download size={15} />
              Download SKILL.md
            </button>
            <button
              type="button"
              className="gold-btn"
              onClick={() => copyText('gemini', skillsPack?.geminiInstructions, 'Gemini Gem instructions')}
              disabled={!skillsPack?.geminiInstructions}
            >
              {copiedKey === 'gemini' ? <Check size={15} /> : <Copy size={15} />}
              Copy Gemini Gem Instructions
            </button>
            <button
              type="button"
              className="gold-btn"
              onClick={() => copyText('chatgpt', skillsPack?.chatGptInstructions, 'ChatGPT Custom GPT instructions')}
              disabled={!skillsPack?.chatGptInstructions}
            >
              {copiedKey === 'chatgpt' ? <Check size={15} /> : <Copy size={15} />}
              Copy ChatGPT Custom GPT Instructions
            </button>
          </div>

          {loadingSkills ? (
            <p className="text-sm">Loading repository skills…</p>
          ) : (
            <div className="gold-skill-guides-grid">
              <div className="gold-skill-guide-card">
                <h3>How to use with Google Gemini (Gems)</h3>
                <ol>
                  <li>Click <strong>Copy Gemini Gem Instructions</strong> above (or open <code>diy-tools/skills/gold-inventory-from-pdf/GEMINI_GEM_INSTRUCTIONS.md</code> in this repo).</li>
                  <li>Go to <strong>gemini.google.com → Explore Gems → New Gem</strong>, name it <em>FinVault Gold PDF &amp; Image Auditor</em>, and paste the instructions.</li>
                  <li>Attach your gold purchase / digital gold / sell PDF statements or receipt photos (JPG, PNG, WEBP, HEIC).</li>
                  <li>Ask Gemini: <em>"Extract all BUY and SELL gold transactions using strict zero-tolerance JSON"</em> (or request the 34-column `.xlsx`).</li>
                  <li>Paste Gemini&apos;s JSON into the <strong>Paste AI JSON → Excel</strong> tab here (or upload the `.xlsx` directly below) — the backend enforces exact ₹0.01 math &amp; zero OOXML date errors before importing.</li>
                </ol>
              </div>

              <div className="gold-skill-guide-card">
                <h3>How to use with ChatGPT (Custom GPT / Projects)</h3>
                <ol>
                  <li>Click <strong>Copy ChatGPT Custom GPT Instructions</strong> (or download the <code>.zip</code> skill bundle containing <code>SKILL.md</code> and the blank template).</li>
                  <li>Open <strong>ChatGPT → Explore GPTs → Create → Configure</strong>, paste the instructions, and enable <strong>Code Interpreter &amp; Data Analysis</strong>.</li>
                  <li>Optionally upload <code>gold_inventory_template.xlsx</code> and <code>SKILL.md</code> into the GPT&apos;s Knowledge files.</li>
                  <li>Drop your PDF bills/statements or receipt photos (JPG, PNG, WEBP, HEIC) and ask ChatGPT to return the validated <code>.xlsx</code> workbook (sheet 1: <code>Gold Holdings</code>, sheet 2: <code>Review</code>) or strict JSON.</li>
                  <li>Upload the generated `.xlsx` below or paste the JSON here to verify and store into your encrypted Gold Inventory.</li>
                </ol>
              </div>
            </div>
          )}
        </div>
      )}
    </section>
  );
}
