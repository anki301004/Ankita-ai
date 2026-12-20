# ANKITA AI — Zero-Cost Multi-API Manager Setup & Deployment

## Strict Zero-Cost Guarantee

All AI requests in ANKITA AI flow through the centralized backend manager (`src/server/apiManager.ts`) with immutable zero-cost policy flags:

- `FREE_ONLY = true`
- `PAID_API_ENABLED = false`
- `AUTO_BILLING = false`
- `AUTO_CREDIT_PURCHASE = false`

Paid models (for example `gpt-4o`, `claude-*`, non-`:free` OpenRouter models, or paid Gemini image models) are rejected automatically. If every configured free provider hits its rate limit, ANKITA AI pauses gracefully and notifies the user instead of sending requests to a paid service.

## Architecture

```text
ANKITA Web App / Android Companion (Zero API keys on device)
        |
        v  (HTTPS)
Express Backend Gateway (server.ts)
        |
        v
Central Zero-Cost API Manager (src/server/apiManager.ts)
  ├── Free Model Eligibility Checker
  ├── Secret Redaction & Masked View
  ├── Per-Provider Quota & Latency Monitor
  ├── Exponential Backoff + Retry-After Handler
  └── Automatic Failover Engine & Cooldown Recovery
        |
        ├── Priority 1: Google Gemini (gemini-helium -> gemini-3.5-flash-lite)
        ├── Priority 2: Groq Cloud (llama-3.3-70b-versatile / openai/gpt-oss-20b)
        ├── Priority 3: OpenRouter Free Models (strictly :free / openrouter/free)
        └── Priority 4: Cloudflare Workers AI (@cf/meta/llama-3.1-8b-instruct)
```

## Environment Variables (Settings > Secrets)

Configure secrets **only on the backend** (never in frontend `VITE_*` variables or inside the Android APK):

| Variable | Provider | Required | Free Tier Notes |
| :--- | :--- | :--- | :--- |
| `GEMINI_API_KEY` | Google Gemini | Primary | Existing integration preserved |
| `GROQ_API_KEY` | Groq Cloud | Optional | Free Developer Tier at `console.groq.com/keys` |
| `GROQ_MODEL` | Groq Cloud | Optional | Defaults to `llama-3.3-70b-versatile` |
| `OPENROUTER_API_KEY` | OpenRouter Free | Optional | Free key at `openrouter.ai/keys`; strictly `:free` models |
| `OPENROUTER_MODEL` | OpenRouter Free | Optional | Defaults to `openrouter/free` |
| `CLOUDFLARE_ACCOUNT_ID` | Cloudflare Workers AI | Optional | Cloudflare dashboard Account ID |
| `CLOUDFLARE_API_TOKEN` | Cloudflare Workers AI | Optional | Workers AI Read/Write token (10,000 free neurons/day) |
| `CLOUDFLARE_MODEL` | Cloudflare Workers AI | Optional | Defaults to `@cf/meta/llama-3.1-8b-instruct` |
| `ANKITA_ADMIN_PASSCODE` | Admin Dashboard | Optional | Protects provider edits/tests (or claim on first run in UI) |

## Admin Dashboard

Open **Tools → AI APIs** inside ANKITA AI to:

- Inspect live status, priority order, masked credentials, local daily/monthly usage, provider-reported remaining quota (when exposed), latency, and failover logs.
- Claim or enter your admin password (stored as an `scrypt` hash in server memory; Bearer session token held only in React memory).
- Enable/disable providers, reorder failover priority, switch verified free models, add custom HTTPS free OpenAI-compatible providers, run real connection tests, and verify live `$0` models on OpenRouter.

## Automated Tests

Run the mock-backed test suite (consumes **zero** real API quota):

```bash
npx tsx --test tests/apiManager.test.ts
```

## Production Deployment

1. Add desired free provider secrets in **Settings → Secrets** (or your host's secret manager).
2. Set `ANKITA_ADMIN_PASSCODE` to a strong password before sharing publicly.
3. Build and run:
   ```bash
   npm run build
   npm start
   ```
4. Pair the Android companion app with your deployed HTTPS URL — it only fetches the masked read-only `/api/providers/status` summary and never stores any AI API keys.
