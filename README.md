# Invoxa — Agentic Document Intelligence Platform

Invoxa is an agentic document extraction, policy validation, and anomaly detection platform for invoices and contracts. It combines deterministic PDF/OCR extraction, a custom ANTLR4 policy DSL, concurrent worker agents, Gemini AI fallback with evidence verification, financial anomaly detection, PostgreSQL persistence, and a React dashboard.

## Architecture

```text
PDFs / Uploads / Gmail / Drive / Watch Folder
        │
        ▼
 [DocumentStream] ──> [Inbox (bounded queue)] ──> [AgentWorker 1..N]
                                                        │
                        classify ──> plan ──> extract ──> verify evidence
                                                        │
                        DSL rules ──> anomaly check ──> retry / escalate
                                                        │
                                                        ▼
              CostLedger · AuditTrail · ReviewQueue · ResultRepository
                                                        │
                                                        ▼
            PostgreSQL · REST API & Dashboard · Email Alerts · JSON/CSV
```

## Key Capabilities

- **Multi-Stage Extraction**: PDFBox text extraction, Tesseract OCR (`binarize` / `deskew` / `normalizeText`), regex, keyword, and spatial layout tools, with recursive `ToolPlanner` and `EvidenceVerifier`.
- **Policy DSL (ANTLR4)**: Declarative field definitions and validation rules (`grammar/DocPolicy.g4`, `policies/invoice.policy`, `policies/contract.policy`) with AST validation, interpreter, and error recovery.
- **Gemini AI Fallback**: Invoked only for `UNKNOWN` documents or missing/low-confidence fields, with strict evidence checking against source text and budget/rate-limit controls.
- **Financial Anomaly Detection**: Detects duplicate invoice numbers across vendors, duplicate vendor amounts, subtotal/tax/total mismatches, and suspicious/future dates (`AnomalyDetector`, `InvoiceRegistry`).
- **Event & Trigger Runtime**: REST upload server (`POST /api/documents/upload`), folder watcher (`data/watch`), scheduled contract expiry checks, low-confidence escalation, and optional Gmail/Drive integration.
- **Dashboard & Persistence**: PostgreSQL storage (`db/schema.sql`), migration command, and a React + TypeScript + Vite web dashboard served at `http://localhost:8080/`.

## Prerequisites

- **JDK 21** (`java` and `javac` on `PATH`)
- **Tesseract OCR** (`tesseract` on `PATH` with `eng` language data, optional — tests skip if absent)
- **PostgreSQL** (optional for CLI runs; required for `db-migrate` and persistent `serve` mode)
- **Node.js & npm** (for building the React dashboard in `dashboard/`)

All Java dependencies (ANTLR 4.13.2, Apache PDFBox 3.0.3, PostgreSQL JDBC, JUnit 4.13.2) are bundled in `lib/`.

## Configuration

Copy `.env.example` to `.env` and configure as needed:

```bash
cp .env.example .env
```

Key environment variables:
- `GEMINI_API_KEY` — Enables Gemini extraction and anomaly investigation
- `DOCAGENT_DB_URL`, `DOCAGENT_DB_USER`, `DOCAGENT_DB_PASSWORD` — PostgreSQL connection
- `DOCAGENT_API_TOKEN` — Bearer token for dashboard and REST API endpoints
- `GOOGLE_CREDENTIALS_PATH` — Optional OAuth client secret for Gmail/Drive triggers

## Usage

Use `./dev.sh` on Linux/macOS or `.\dev.ps1` on Windows:

```bash
# Run the full JUnit test suite (315 tests)
./dev.sh test

# Generate sample invoice & contract PDFs in samples/inbox
./dev.sh samples

# Process samples/inbox with 4 concurrent agent workers
./dev.sh run

# Run the financial anomaly detection demo
./dev.sh run --inbox samples/anomaly-demo --workers 1

# Initialize or migrate PostgreSQL schema
./dev.sh db-migrate

# Check upcoming contract expirations
./dev.sh contracts --today 2027-12-21

# Validate a policy file and inspect diagnostics
./dev.sh check policies/broken/broken.policy

# Build the React dashboard
cd dashboard && npm install && npm run build && cd ..

# Start the server (REST API, dashboard UI, folder watcher, scheduler)
./dev.sh serve --port 8080
```

## Project Layout

| Path | Description |
|------|-------------|
| `grammar/DocPolicy.g4` | ANTLR4 grammar for the policy DSL |
| `policies/` | Invoice (`invoice.policy`) and contract (`contract.policy`) rule sets |
| `src/main/java/docagent/model` | Immutable domain records (`DocumentRecord`, `FieldValue`, `ExtractionResult`) |
| `src/main/java/docagent/adt` | Thread-safe ADTs (`DocumentState`, `CostLedger`, `AuditTrail`, `ReviewQueue`, `ResultRepository`) |
| `src/main/java/docagent/ingest` | PDF loading, Tesseract OCR wrapper, and image/text cleanup |
| `src/main/java/docagent/extract` | Value parser, regex/keyword/layout tools, `ToolPlanner`, `EvidenceVerifier` |
| `src/main/java/docagent/dsl` | Policy AST, ANTLR visitor, validator, interpreter, and pretty-printer |
| `src/main/java/docagent/ai` | Gemini REST client, prompt templates, response parser, and usage tracker |
| `src/main/java/docagent/anomaly` | Anomaly rules, `InvoiceRegistry`, and investigation agent |
| `src/main/java/docagent/agent` | `DocumentAgent`, `Inbox`, `DocumentStream`, `AgentWorker`, `Orchestrator` |
| `src/main/java/docagent/event` | Event validation, routing, idempotency, and status tracking |
| `src/main/java/docagent/trigger` | HTTP upload/dashboard server, folder watcher, scheduler, and triggers |
| `src/main/java/docagent/db` | PostgreSQL schema migration and repository implementations |
| `src/main/java/docagent/google` | Gmail & Google Drive triggers, OAuth PKCE flow, and safe downloads |
| `src/main/java/docagent/notify` | Notification dispatcher, deduplication, and email alerts |
| `src/test/java/docagent` | Unit, concurrency, DSL, OCR, anomaly, and regression tests |
| `dashboard/` | React + TypeScript + Vite web dashboard |
| `db/` | SQL schema definitions |
| `samples/` | Sample source texts, generated PDFs, and anomaly demo files |
