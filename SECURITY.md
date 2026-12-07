# Security policy

## Reporting a vulnerability

Do not publish API keys, recordings, transcripts, personal information, or exploit details in a public issue. Contact the repository maintainer privately with a concise impact description and reproduction steps.

## Security notes

- The Gemini API key is saved in ordinary Android `SharedPreferences`; it is not encrypted by this application as a dedicated secret-management design.
- Do not commit keys or distribute device backups/debug builds that contain a personal key.
- If a key is exposed, revoke or rotate it with the provider and clear the app's stored value.
- Audio sent for processing is transmitted to the Gemini API. Obtain consent before recording or uploading other people's speech.
- Public/multi-user distribution should use a protected backend to hold provider credentials and enforce authentication/quotas.
