# FinVault — 100% Local Personal Finance & Statement Analyzer

A privacy-first, local-only personal finance hub designed for **8 GB RAM** laptops on **Windows and macOS** without Docker.

## Architecture
- **PostgreSQL 16+ (Native):** Relational tables + `JSONB` raw statement storage.
- **Java Spring Boot (`backend/`, `-Xmx512m`):** Deterministic financial calculations, AES-256-GCM master-passphrase vault, multi-Gmail sync orchestrator, and local Ollama AI routing.
- **Python FastAPI (`worker/`, `127.0.0.1:8001`):** Local PDF unlocking (`pikepdf`) and structured statement extraction (`pdfplumber` / `PyMuPDF`).
- **React + TypeScript + Tailwind (`frontend/`):** 4-section dashboard (**Portfolio**, **Accounts & Holdings**, **Trends**, **Finance Agent**) with Dark/Light mode.
- **Ollama (`127.0.0.1:11434`):** 100% offline LLM inference (`qwen2.5:1.5b` or `qwen2.5-coder:3b`) with `keep_alive: 2m` and `temperature: 0.0`.

## Quick Start
See [docs/SETUP.md](docs/SETUP.md) for:
1. Native PostgreSQL installation & database creation
2. Local Ollama 8 GB RAM setup
3. Free Google Cloud Gmail OAuth2 setup
4. Running the Backend, Worker, and Frontend
