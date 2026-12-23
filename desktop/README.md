# NexaChat Desktop (Electron)

Official desktop wrapper for NexaChat Social and Messenger, built with Electron for macOS, Windows, and Linux.

## Security Model

- Context isolation enabled (`contextIsolation: true`), Node integration disabled (`nodeIntegration: false`), renderer sandbox enabled (`sandbox: true`).
- Only `https://nexachat.io.vn` and `https://www.nexachat.io.vn` (plus explicit local `NEXACHAT_DESKTOP_ORIGIN` overrides in development) can load inside the application window.
- Official auxiliary pages outside the `/social/` app route (such as `/download.html`, `/privacy.html`, and `/delete-account.html`), plus all other HTTPS links, open in the user's system browser via sanitized `shell.openExternal` so the app window stays on the NexaChat app.
- All permissions default to deny, permitting only notifications, media, clipboard, and geolocation on the allowed NexaChat origin.

## Window state, language and offline recovery

- Window bounds and maximized state are stored in `window-state.json` under Electron's `userData` directory. Restored bounds are validated and clamped to a visible display, and missing or corrupt files fall back to the default 1220x820 window.
- The web app reports language and theme choices through the preload bridge (`setLanguage`, `setTheme`); the main process persists them in `preferences.json` under `userData`. The offline recovery page uses the stored language, and the native window background follows the stored theme (or the OS theme when no choice is stored).
- Tray and close behavior is unchanged: a tray icon is created on every platform, closing the window hides it on macOS and quits on Windows/Linux.

## Development & Packaging

```bash
cd desktop
npm install
npm test
npm start
```

Build installers:

```bash
npm run dist:mac     # macOS .dmg + .zip
npm run dist:win     # Windows .exe (NSIS)
npm run dist:linux   # Linux .AppImage
```
