# Public booking, AI dispatch and booking revisions (1.4.3)
 
## Deploy in a staging project first
1. Apply the SQL files in this order: dispatch.sql (existing base), dispatch-ai.sql, dispatch-public-intake.sql, dispatch-public-confirmation.sql, dispatch-booking-revisions.sql. On an existing deployment apply only missing migrations; do not reset production data.
2. The repository includes supabase/config.toml with verify_jwt = false specifically for public-booking. Deploy the public-booking Supabase Edge Function with JWT verification disabled specifically for this function (it validates the configured origin, request fields, an optional honeypot and the database-enforced rate limits). E.g. supabase functions deploy public-booking --no-verify-jwt --project-ref YOUR_PROJECT_REF
3. Configure Edge Function secrets PUBLIC_BOOKING_ORIGIN (the exact origin, e.g. https://mrjohndowe.github.io, without path or trailing slash) only; CAPTCHA is no longer required. Supabase provides its URL and named secret-key dictionary in SUPABASE_SECRET_KEYS. The function reads the default entry, or the entry named by optional PUBLIC_BOOKING_SECRET_KEY_NAME. Keep the secret key and dictionary private; the function sends the secret only in the apikey header.
4. Keep the existing DISPATCH_SUPABASE_URL and DISPATCH_SUPABASE_PUBLISHABLE_KEY GitHub Actions secrets. No Turnstile site-key variable is required. Deploy the updated Edge Function before the updated Pages site.
5. Deploy Pages. Sign in as dispatcher, enable public bookings, then share the generated link. The site lists enabled companies through GET /functions/v1/public-booking/companies using the default entry of SUPABASE_PUBLISHABLE_KEYS (optional PUBLIC_BOOKING_PUBLISHABLE_KEY_NAME override). Booking requests use POST /functions/v1/public-booking. Both routes enforce the configured public origin. Public submissions create pending requests, not confirmed rides. Confirm, review, and assign them from the dispatch dashboard. The round-trip checkbox adds a return-to-pickup note visible to dispatch and the Android driver; arrange the return time with the customer. It does not create a second booking automatically. The public endpoint no longer uses CAPTCHA and relies on the current per-phone and per-company database limits, idempotency, origin checks, input validation and a basic honeypot. These reduce but do not prevent automated submissions; do not enable unattended AI calls without effective phone ownership verification.
6. Update every driver to Android 1.4.3 before relying on edits/removals/reassignment. Old apps ignore revisions. Driver pairing must be connected and sharing active; the new protocol polls events and acknowledges each event separately. Delivery is not driver acceptance or ride completion.
 
## Verification provider (Wajo/Fo)
Wajo's public help describes outbound calling and a Claude/Fo connector, but does not document a generic outbound REST call + completion webhook contract. No fictitious Wajo endpoint is used. Automatic calls are NOT active out of the box.
 
A supported business agent or provider integration should call the dedicated verifier RPCs below from a secure scheduler/worker, typically every minute. A consented request becomes claimable five minutes after submission; no consent means manual review. Claim one job, call the provided phone number once, identify the company and AI, disclose recording if applicable, verify their ride, respect opt-outs and record only one outcome. Do not call if the customer changed or withdrew consent. Use a provider that supports idempotency and status callbacks; do not automatically retry uncertain calls. A claimed job is deliberately not auto-reclaimed (avoid duplicate calls); dispatchers can handle it manually. Never send a service-role key to the phone provider.
 
Set up a verifier key using the dashboard. Store it server-side and use it as p_key, not the publishable key. Rotate/revoke in dispatcher settings. A successful confirmation can assign the nearest eligible driver when independently verified pickup coordinates and trip duration are provided; without them the confirmed ride stays pending for manual dispatch. The current ranking uses straight-line distance, a conservative 20 mph estimate and a scheduling buffer, not a road routing service. It checks live GPS freshness, pairing, current availability, company ownership and overlapping bookings. The estimate cannot guarantee an actual arrival time. ASAP rides are scheduled with travel and buffer time. Use a routing provider in future for genuine road ETA. There is no automatic driver-acceptance timeout/reassignment yet.
 
## RPC API
Base URL: https://YOUR_PROJECT.supabase.co/rest/v1/rpc
Method: POST, Content-Type: application/json, apikey: YOUR_PUBLISHABLE_KEY.
Privileged dispatcher actions also require Authorization: Bearer SUPABASE_USER_ACCESS_TOKEN. AI/verification RPCs use their own scoped secret in p_key. Invoke only server-side; never put these secrets in public Pages or URLs.
 
| Function | Body fields |
| --- | --- |
| dispatch_ai_drivers | p_key |
| dispatch_ai_book | p_key, p_id (client UUID, reuse for retries), p_driver_id, p_customer, p_phone, p_pickup, p_destination, p_pickup_at (ISO 8601), p_drive_minutes, p_arrive_by (nullable) |
| dispatch_ai_find_bookings | p_key, p_query (name, phone or UUID; empty lists up to 50) |
| dispatch_ai_edit_booking | p_key, p_id, p_revision (from search), p_driver_id, p_customer, p_phone, p_pickup, p_destination, p_pickup_at, p_drive_minutes, p_arrive_by |
| dispatch_ai_booking_status | p_key, p_id |
| claim_dispatch_confirmation | p_key (dedicated verifier key) |
| finish_dispatch_confirmation | p_key, p_id, p_claim (from claim), p_result (confirmed, no_answer, declined), p_lat, p_lon, p_trip_minutes (nullable; verified values only) |
 
Claim returns null when nothing is due. Confirmation returns a UUID of the selected driver or null if kept pending. Do not infer actual call success from a database acknowledgment. Only authenticated dispatchers may cancel/delete via their dashboard; the verifier cannot edit bookings or clear another company's queue. A company AI credential can edit existing dispatched bookings on the company's behalf.
 
## Testing
Run the three *.test.mjs files in an isolated local PGlite installation, passing the path to @electric-sql/pglite as the first CLI argument. Tests do not access the live project and use fake customers. Before going live test the Edge Function with a configured public origin, complete a sample one-way and round-trip booking on Pages, and verify an actual driver's updated Android app receives, updates, and removes a sample booking. Do not call real customers during tests.
