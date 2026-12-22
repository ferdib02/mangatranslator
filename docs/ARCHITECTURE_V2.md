# Manga Translator 2.0 — Architecture

## Goals
- Preserve the current overlay, OCR and direct-provider BYOK experience.
- Make sign-in optional: local translation and BYOK must continue to work without an account.
- Add an authenticated cloud translation path without embedding provider secrets in the APK.
- Keep the first release as a modular monolith: Supabase Auth, Postgres and Edge Functions.

## Current app boundary
The existing Android app requests Android overlay and MediaProjection permissions. These are operating-system permissions, not user authentication. The current BYOK flow stores provider keys locally and calls Anthropic/Gemini directly. Do not silently migrate or upload those keys.

## Target modes
1. **Local / no account** — OCR and any on-device/free translation provider.
2. **BYOK / no account** — user-owned provider key, stored locally using Android Keystore-backed encryption; requests go directly to the provider.
3. **Cloud / account required** — Android sends OCR text and language settings to a Supabase Edge Function. The function authenticates the user and calls the configured provider using a server-side secret.

The app must never send a screenshot to the cloud by default. Send only the OCR text needed for translation. Make cloud processing explicit in the UI and explain retention before enabling it.

## Backend
- Supabase Auth: optional email/password or supported OAuth sign-in.
- Postgres: profile and usage ledger, protected by Row Level Security.
- Edge Functions: authenticated cloud translation and future account operations.
- Secrets: provider API keys configured as Supabase Function secrets; never committed.
- Billing: intentionally out of scope for this phase. Do not trust a client-side premium flag; enforce entitlements server-side when billing is introduced.

## Suggested Android modules
- `AuthManager`: sign-in state and Supabase Auth operations.
- `TokenManager`: delegate token lifecycle to the Supabase SDK; do not hand-roll refresh tokens.
- `ApiClient`: typed calls to Edge Functions.
- `UserRepository`: profile and settings sync.
- `TranslationProvider`: common interface for local, BYOK and cloud providers.
- `CloudTranslationProvider`: calls the authenticated Edge Function.
- `ByokKeyStore`: Keystore-backed encryption; never log or sync secrets.

Keep OverlayService independent of authentication. Inject a TranslationProvider (or provider factory) into the translation flow so overlay lifecycle does not depend on network login.

## Cloud API contract
`POST /functions/v1/translate`

Request:
```json
{
  "text": "OCR text to translate",
  "sourceLanguage": "ja",
  "targetLanguage": "it"
}
```

Response:
```json
{
  "translation": "Testo tradotto",
  "provider": "gemini"
}
```

The endpoint requires a valid Supabase user session. Set limits and usage accounting before exposing it publicly. Reject empty/oversized text and unsupported language codes.

## Security and privacy
- HTTPS only.
- Supabase Auth owns access/refresh token lifecycle; persist sessions only using the SDK's secure storage guidance.
- Use Android Keystore-backed encryption for BYOK keys. SharedPreferences MODE_PRIVATE alone is not encryption.
- Never put service-role keys or model-provider keys in Android resources, BuildConfig, source control or the APK.
- Do not log API keys, access tokens, OCR text or translated text.
- Apply request size limits, per-user rate limits, timeouts and provider error normalization.
- RLS is enabled on every user-owned table; users can read/update only their own row.
- Provide a clear sign-out and cloud-data deletion path.
- Keep cloud translation opt-in. BYOK keys stay on device.

## Environment setup
Configure these as Supabase Edge Function secrets (not in Git):
- `GEMINI_API_KEY`
- Optionally `GEMINI_MODEL` (defaults in the function)

Deploy with the Supabase CLI after linking the project. See the implementation plan for rollout order.

## Rollout
1. Add Supabase project and configure Auth providers.
2. Apply SQL migration and deploy the Edge Function.
3. Add Supabase client and AuthManager to Android.
4. Implement ByokKeyStore and migrate existing BYOK values safely (with user consent and a recovery path).
5. Add CloudTranslationProvider behind an explicit user setting.
6. Add rate limits, monitoring and privacy disclosures.
7. Add Google Play Billing only when paid entitlements are ready.

## Non-goals in this branch
This is an architecture and backend starter, not a claim that the current Android app has been fully migrated. Existing activities/services are intentionally left untouched until Gradle configuration, package name, minSdk and current dependency versions are verified.
