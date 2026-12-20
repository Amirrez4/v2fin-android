# Contributing to V2Fin

Thank you for helping improve V2Fin!

## Build Flavors
- `direct`: Official release build with redacted crash diagnostics enabled by default (configurable in Settings).
- `foss`: F-Droid compliant build with opt-in diagnostics disabled by default and no private endpoints embedded.

## Running Verification
```bash
gradle testDirectDebugUnitTest testFossDebugUnitTest lintDirectDebug lintFossDebug
```
