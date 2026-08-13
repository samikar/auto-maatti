# Auto Maatti briefing worker

This Cloudflare Worker keeps the OpenAI API key out of the Android APK. It accepts only Auto Maatti's news or structured weather payload, creates a short Finnish or English spoken script, and returns MP3 audio.

## Deploy

1. Install Node.js and authenticate Wrangler: `npx wrangler login`.
2. From this directory, store the two secrets:
   - `npx wrangler secret put OPENAI_API_KEY`
   - `npx wrangler secret put AUTO_MAATTI_CLIENT_TOKEN`
3. Use a long random value for `AUTO_MAATTI_CLIENT_TOKEN`; it protects this personal endpoint from casual abuse.
4. Deploy with `npx wrangler deploy`.
5. Open Auto Maatti on the phone and enter the resulting HTTPS Worker URL and the same client token.

The Android app never receives the OpenAI key. The client token is not an OpenAI credential and can be rotated independently. For broader distribution, replace this shared token with real user authentication and server-side rate limiting.
