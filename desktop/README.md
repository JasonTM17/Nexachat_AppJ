# NexaChat Desktop (Electron)

Official desktop wrapper for NexaChat Social and Messenger, built with Electron for macOS, Windows, and Linux.

## Security Model

- Context isolation enabled (`contextIsolation: true`), Node integration disabled (`nodeIntegration: false`), renderer sandbox enabled (`sandbox: true`).
- Only `https://nexachat.io.vn` and `https://www.nexachat.io.vn` (plus explicit local `NEXACHAT_DESKTOP_ORIGIN` overrides in development) can load inside the application window.
- All other HTTPS links open in the user's system browser via sanitized `shell.openExternal`.
- All permissions default to deny, permitting only notifications, media, clipboard, and geolocation on the allowed NexaChat origin.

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
