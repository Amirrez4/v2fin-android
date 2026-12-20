# Security Policy

If you discover a security vulnerability in V2Fin, please report it privately via GitHub Security Advisories instead of opening a public issue.

## Repository Hygiene
- Do not commit API keys, signing keystores, `local.properties`, bank card numbers, prebuilt native binaries (`.so`), rule sets (`.srs`), or telemetry CSV exports.
- The `foss` flavor builds with zero private endpoints and opt-in diagnostics disabled by default.
