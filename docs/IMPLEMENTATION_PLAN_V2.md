# Manga Translator 2.0 — Implementation plan

## Phase 1 — backend foundation
- [ ] Create a Supabase project and configure Auth providers.
- [ ] Set the project URL and anon/publishable key in Android local configuration (never commit secrets).
- [ ] Apply `supabase/migrations/202612220001_initial_v2.sql`.
- [ ] Set `GEMINI_API_KEY` as a Supabase Function secret.
- [ ] Deploy `supabase/functions/translate`.
- [ ] Add per-user quotas/rate limiting and request monitoring before public rollout.

## Phase 2 — Android integration
- [ ] Confirm package name, Gradle/AGP/Kotlin versions, minSdk and current networking stack.
- [ ] Add Supabase Kotlin SDK using versions compatible with the project.
- [ ] Implement AuthManager and optional sign-in UI.
- [ ] Implement Keystore-backed BYOK storage and a consent-based migration from existing preferences.
- [ ] Add TranslationProvider abstraction and adapt current Claude/Gemini calls without changing overlay behavior.
- [ ] Add CloudTranslationProvider; require explicit opt-in and a valid session.
- [ ] Ensure logout returns the app to local/BYOK mode without deleting local provider settings.

## Phase 3 — hardening
- [ ] Add automated tests for auth state, provider selection, errors and offline fallback.
- [ ] Add server-side quotas and abuse protection.
- [ ] Add privacy notice for OCR text sent to cloud.
- [ ] Add account deletion and data export flows.
- [ ] Verify no secrets or user text appear in logs.

## Phase 4 — monetization (later)
- [ ] Integrate Google Play Billing.
- [ ] Verify purchases server-side.
- [ ] Store entitlements server-side and enforce them in the Edge Function.
- [ ] Never accept a client-supplied `isPremium` flag as authorization.

## Acceptance criteria
- App remains usable without an account.
- BYOK requests still go directly to the selected provider and keys never leave the device.
- Cloud translation fails closed when there is no valid session.
- Overlay and MediaProjection permissions remain independent of account state.
- Provider failures produce a safe, user-readable error and do not crash OverlayService.
