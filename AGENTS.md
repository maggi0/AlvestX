# AlvestX contributor instructions

## Product and principles
AlvestX is an investment research and decision-support application, not an automated trading system. Make financial claims traceable to provider data or documented calculations. Preserve source, observation/reporting time, currency/units, and quality/freshness metadata. Missing data is unknown; never fabricate or silently substitute financial values. Keep AI output distinct from verified facts and calculations.

## Repository structure
- `src/main/java/com/alvestx`: Spring Boot modular monolith. Group future domain code into modules such as `company`, `marketdata`, `fundamentals`, `portfolio`, `risk`, `research`, `agents`, and `knowledge`.
- `src/main/resources/db/migration`: ordered Flyway migrations; never edit a migration after it has been applied.
- `frontend`: Next.js App Router, React, TypeScript, Tailwind.
- `docs`: architecture, roadmap, API contracts, and ADRs.
- `docker-compose.yml`: local PostgreSQL with pgvector.

## Engineering rules
- Inspect existing code and relevant docs before a significant change. State assumptions in the plan or ADR when choices affect architecture or financial meaning.
- Keep business logic independent of web controllers and provider SDKs. Use small domain services and explicit provider ports/adapters when a second provider or test seam justifies them; avoid speculative abstraction.
- Controllers expose DTOs, not persistence entities. Validate external and user input. Do not log secrets or sensitive data.
- Store money and financial ratios with `BigDecimal`; include currency, scale/units, dates, source provenance, and data-quality state as appropriate. Avoid floating-point financial arithmetic.
- Portfolio balances must ultimately be derived from transactions. AI tools must be read-only; never add trade execution.
- Never commit credentials. Add placeholder variable names to `.env.example`, not real secrets.
- Keep UI labels explicit about whether data is live, delayed, historical, illustrative, or unavailable. Never imply mock values are actual market data.
- Keep changes incremental and update docs/ADRs when behavior or architecture changes.

## Verification
- Backend: `./mvnw test` (Windows: `mvnw.cmd test`) or `mvn test` if Maven is installed.
- Frontend: from `frontend`, `npm ci`, `npm run lint`, and `npm run build`.
- Local database: `docker compose up -d postgres`; check `/actuator/health` and `/api/health`.
- Do not claim checks passed unless they were run. If tools are unavailable, report the limitation and the exact command to run.

## Initial security boundary
This is a local development starter. Current API authorization is intentionally permissive and must not be exposed publicly until authentication, authorization, CORS, and deployment secrets are configured and reviewed.
