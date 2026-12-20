# Privacy Policy — V2Fin Android

V2Fin is designed with privacy and minimal data collection in mind.

## Data We Do NOT Collect
- Browsing history, DNS queries, or destination IP addresses.
- Bank card numbers or payment credentials (card-to-card payments happen exclusively on the web portal, never inside the APK).
- Raw subscription links or authentication tokens in diagnostic logs.

## Optional Diagnostics & Crash Reports
- In the **`direct`** build, redacted crash and diagnostic reports are enabled by default and can be toggled off at any time in **Settings → Diagnostics**.
- In the **`foss`** (F-Droid) build, diagnostic uploads are **disabled by default** and strictly opt-in.
- Before any report leaves your device, tokens, URIs, IPv4 addresses, and card-like numbers are stripped by `LogRedactor`.

## Local Storage
- Session tokens and account metadata are stored locally using Android `EncryptedSharedPreferences`.
- Connection history for smart carrier selection stays on-device in a local Room database.
