# Hello

Minimal Plant that verifies the Soil runtime:

- served from `https://localhost/hello/`
- `window.isSecureContext === true` (so service workers / WebCrypto work)
- `crypto.subtle` is available
- `window.close()` pops back to the launcher
