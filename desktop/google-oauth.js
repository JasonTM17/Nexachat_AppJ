'use strict';

const crypto = require('node:crypto');
const http = require('node:http');
const { URL } = require('node:url');

const GOOGLE_OAUTH_URL = 'https://accounts.google.com/o/oauth2/v2/auth';
const DEFAULT_TIMEOUT_MS = 120_000;
const MAX_COMPLETE_BODY_BYTES = 16_384;
const STATE_PATTERN = /^desk\.([0-9]{4,5})\.([0-9a-f]{32})\.([0-9a-f]{32})$/;

function constantTimeEqual(a, b) {
  const bufA = Buffer.from(String(a || ''), 'utf8');
  const bufB = Buffer.from(String(b || ''), 'utf8');
  if (bufA.length === 0 || bufA.length !== bufB.length) return false;
  return crypto.timingSafeEqual(bufA, bufB);
}

function buildCallbackHtml(nonce, locale) {
  const primary = String(locale || '').trim().toLowerCase().split(/[-_]/, 1)[0];
  const CALLBACK_COPY = {
    en: {
      lang: 'en',
      title: 'Google Sign-In — NexaChat Desktop',
      heading: 'Completing sign-in…',
      doneHeading: 'Sign-in complete',
      failHeading: 'Sign-in not completed',
      cancelledHeading: 'Sign-in cancelled',
      doneMsg: 'Sign-in handed back to NexaChat Desktop. You can close this browser tab.',
      failMsg: 'Could not complete handoff to NexaChat Desktop. Please close this tab and try again in the app.',
      cancelledMsg: 'Google sign-in was cancelled. Return to NexaChat Desktop and try again.',
      expiredHeading: 'Sign-in request expired',
      expiredMsg: 'This Google sign-in request has expired or was already completed. Return to NexaChat Desktop and start again.',
    },
    vi: {
      lang: 'vi',
      title: 'Đăng nhập Google — NexaChat Desktop',
      heading: 'Đang hoàn tất đăng nhập…',
      doneHeading: 'Đăng nhập hoàn tất',
      failHeading: 'Chưa hoàn tất đăng nhập',
      cancelledHeading: 'Đăng nhập đã bị hủy',
      doneMsg: 'Đã chuyển kết quả về NexaChat Desktop. Bạn có thể đóng tab trình duyệt này.',
      failMsg: 'Không thể chuyển kết quả về NexaChat Desktop. Vui lòng đóng tab này và thử lại trong ứng dụng.',
      cancelledMsg: 'Bạn đã hủy đăng nhập Google. Hãy quay lại NexaChat Desktop và thử lại.',
      expiredHeading: 'Yêu cầu đăng nhập đã hết hạn',
      expiredMsg: 'Phiên đăng nhập Google này đã hết hạn hoặc đã được hoàn tất. Hãy quay lại NexaChat Desktop và bắt đầu lại.',
    },
    ja: {
      lang: 'ja',
      title: 'Google でログイン — NexaChat Desktop',
      heading: 'ログイン処理を完了しています…',
      doneHeading: 'ログイン完了',
      failHeading: 'ログインできませんでした',
      cancelledHeading: 'ログインがキャンセルされました',
      doneMsg: 'NexaChat Desktop に結果を送信しました。このタブは閉じて構いません。',
      failMsg: 'NexaChat Desktop への引き継ぎに失敗しました。このタブを閉じてアプリからやり直してください。',
      cancelledMsg: 'Google ログインがキャンセルされました。NexaChat Desktop に戻って再試行してください。',
      expiredHeading: 'ログインリクエストの有効期限切れ',
      expiredMsg: 'このリクエストは期限切れか、すでに完了しています。NexaChat Desktop に戻ってやり直してください。',
    },
    ko: {
      lang: 'ko',
      title: 'Google 로그인 — NexaChat Desktop',
      heading: '로그인을 완료하는 중…',
      doneHeading: '로그인 완료',
      failHeading: '로그인이 완료되지 않았습니다',
      cancelledHeading: '로그인이 취소되었습니다',
      doneMsg: 'NexaChat Desktop으로 결과를 전달했습니다. 이 브라우저 탭을 닫으셔도 됩니다.',
      failMsg: 'NexaChat Desktop으로 전달하지 못했습니다. 이 탭을 닫고 앱에서 다시 시도하세요.',
      cancelledMsg: 'Google 로그인이 취소되었습니다. NexaChat Desktop으로 돌아가 다시 시도하세요.',
      expiredHeading: '로그인 요청 만료',
      expiredMsg: '이 Google 로그인 요청은 만료되었거나 이미 완료되었습니다. NexaChat Desktop에서 다시 시작하세요.',
    },
    zh: {
      lang: 'zh-CN',
      title: 'Google 登录 — NexaChat Desktop',
      heading: '正在完成登录…',
      doneHeading: '登录完成',
      failHeading: '登录未完成',
      cancelledHeading: '登录已取消',
      doneMsg: '结果已传回 NexaChat Desktop。您可以关闭此浏览器标签页。',
      failMsg: '无法将结果传回 NexaChat Desktop。请关闭此标签页并在应用中重试。',
      cancelledMsg: '已取消 Google 登录。请返回 NexaChat Desktop 重试。',
      expiredHeading: '登录请求已过期',
      expiredMsg: '此 Google 登录请求已过期或已完成。请返回 NexaChat Desktop 重新开始。',
    },
    es: {
      lang: 'es',
      title: 'Iniciar sesión con Google — NexaChat Desktop',
      heading: 'Completando inicio de sesión…',
      doneHeading: 'Inicio de sesión completado',
      failHeading: 'No se completó el inicio de sesión',
      cancelledHeading: 'Inicio de sesión cancelado',
      doneMsg: 'Inicio de sesión devuelto a NexaChat Desktop. Puedes cerrar esta pestaña.',
      failMsg: 'No se pudo completar el retorno a NexaChat Desktop. Cierra esta pestaña y vuelve a intentarlo en la aplicación.',
      cancelledMsg: 'Se canceló el inicio de sesión con Google. Vuelve a NexaChat Desktop e inténtalo de nuevo.',
      expiredHeading: 'Solicitud de inicio de sesión caducada',
      expiredMsg: 'Esta solicitud de Google ha caducado o ya se completó. Vuelve a NexaChat Desktop e inténtalo de nuevo.',
    },
  };
  const c = CALLBACK_COPY[primary] || CALLBACK_COPY.en;
  const { title, heading, doneHeading, failHeading, cancelledHeading, doneMsg, failMsg, cancelledMsg, expiredHeading, expiredMsg } = c;

  return `<!DOCTYPE html>
<html lang="${c.lang}">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>${title}</title>
  <style nonce="${nonce}">
    body{font-family:system-ui,-apple-system,sans-serif;background:#151316;color:#f5f1f3;margin:0;min-height:100vh;display:grid;place-items:center;padding:24px}
    main{max-width:440px;padding:28px;border:1px solid rgba(255,255,255,.14);border-radius:16px;background:#1f1c21;text-align:center}
    h1{font-size:1.15rem;margin:0 0 10px}
    p{font-size:.95rem;line-height:1.5;margin:0;color:#d6cfd4}
    @media (prefers-color-scheme: light) {
      body{background:#f5f1f3;color:#1d1b1e}
      main{border-color:rgba(29,27,30,.14);background:#ffffff}
      p{color:#5c5058}
    }
  </style>
</head>
<body>
  <main>
    <h1 id="title">${heading}</h1>
    <p id="status" role="status" aria-live="polite"></p>
  </main>
  <script nonce="${nonce}">
    (function () {
      const results = {
        done: { heading: ${JSON.stringify(doneHeading)}, text: ${JSON.stringify(doneMsg)} },
        cancelled: { heading: ${JSON.stringify(cancelledHeading)}, text: ${JSON.stringify(cancelledMsg)} },
        expired: { heading: ${JSON.stringify(expiredHeading)}, text: ${JSON.stringify(expiredMsg)} },
        failed: { heading: ${JSON.stringify(failHeading)}, text: ${JSON.stringify(failMsg)} },
      };
      const titleEl = document.getElementById('title');
      const statusEl = document.getElementById('status');
      function showResult(kind) {
        const result = results[kind] || results.failed;
        if (titleEl) titleEl.textContent = result.heading;
        if (statusEl) statusEl.textContent = result.text;
        document.title = result.heading + ' — NexaChat Desktop';
      }
      try {
        const rawHash = window.location.hash || '';
        const params = new URLSearchParams(rawHash.startsWith('#') ? rawHash.slice(1) : rawHash);
        const state = params.get('state') || '';
        const idToken = params.get('id_token') || '';
        const error = params.get('error') || '';
        if (window.history && typeof window.history.replaceState === 'function') {
          window.history.replaceState(null, '', '/oauth/callback');
        }
        fetch('/oauth/complete', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ state, idToken, error }),
          cache: 'no-store',
        }).then((res) => {
          if (res.status === 410) {
            const err = new Error('EXPIRED');
            err.kind = 'expired';
            throw err;
          }
          if (!res.ok) throw new Error('HTTP ' + res.status);
          return res.json();
        }).then((data) => {
          if (!data || data.accepted !== true) {
            showResult(data && data.error === 'cancelled' ? 'cancelled' : 'failed');
            return;
          }
          showResult('done');
          try { window.close(); } catch {}
        }).catch((err) => {
          showResult(err && err.kind === 'expired' ? 'expired' : 'failed');
        });
      } catch {
        showResult('failed');
      }
    })();
  </script>
</body>
</html>`;
}

function createDesktopGoogleOAuthManager({
  openExternal,
  isAllowedRedirectUri,
  getLocale = () => 'en',
  onFocusWindow = () => {},
  timeoutMs = DEFAULT_TIMEOUT_MS,
} = {}) {
  let activeSession = null;

  function cancelActive(reasonCode = 'GOOGLE_CANCELLED') {
    if (!activeSession) return false;
    const session = activeSession;
    activeSession = null;
    session.finish(new Error(reasonCode), null);
    return true;
  }

  async function acquireGoogleOidcToken({ clientId, nonce, redirectUri }) {
    const cleanClientId = String(clientId || '').trim();
    const cleanNonce = String(nonce || '').trim();
    const cleanRedirectUri = String(redirectUri || '').trim();
    if (!cleanClientId) {
      throw new Error('GOOGLE_NOT_CONFIGURED');
    }
    if (!cleanNonce || !cleanRedirectUri || typeof openExternal !== 'function') {
      throw new Error('GOOGLE_UNAVAILABLE');
    }
    if (typeof isAllowedRedirectUri === 'function' && !isAllowedRedirectUri(cleanRedirectUri)) {
      throw new Error('GOOGLE_UNAVAILABLE');
    }

    cancelActive('GOOGLE_CANCELLED');

    const csrfHex = crypto.randomBytes(16).toString('hex');
    const relayHex = crypto.randomBytes(16).toString('hex');

    return new Promise((resolve, reject) => {
      let settled = false;
      let timer = null;
      let expectedState = '';
      let expectedHost = '';
      let expectedOrigin = '';

      const server = http.createServer((req, res) => {
        if (settled) {
          res.writeHead(410, {
            'Content-Type': 'application/json',
            'Cache-Control': 'no-store',
            'Connection': 'close',
          });
          res.end(JSON.stringify({ ok: false }));
          return;
        }
        const reqHost = String(req.headers.host || '');
        if (!expectedHost || reqHost !== expectedHost) {
          res.writeHead(403, { 'Content-Type': 'text/plain; charset=utf-8' });
          res.end('Forbidden');
          return;
        }

        let reqUrl;
        try {
          reqUrl = new URL(req.url || '/', expectedOrigin);
        } catch {
          res.writeHead(400, { 'Content-Type': 'text/plain; charset=utf-8' });
          res.end('Bad Request');
          return;
        }
        if (reqUrl.origin !== expectedOrigin) {
          res.writeHead(403, { 'Content-Type': 'text/plain; charset=utf-8' });
          res.end('Forbidden');
          return;
        }
        if (req.method === 'GET' && reqUrl.pathname === '/oauth/callback') {
          const cspNonce = crypto.randomBytes(16).toString('base64');
          const html = buildCallbackHtml(cspNonce, getLocale());
          res.writeHead(200, {
            'Content-Type': 'text/html; charset=utf-8',
            'Cache-Control': 'no-store',
            'Referrer-Policy': 'no-referrer',
            'X-Content-Type-Options': 'nosniff',
            'X-Frame-Options': 'DENY',
            'Content-Security-Policy': [
              "default-src 'none'",
              `script-src 'nonce-${cspNonce}'`,
              `style-src 'nonce-${cspNonce}'`,
              "connect-src 'self'",
              "base-uri 'none'",
              "form-action 'none'",
              "frame-ancestors 'none'",
            ].join('; '),
          });
          res.end(html);
          return;
        }

        if (req.method === 'POST' && reqUrl.pathname === '/oauth/complete') {
          const originHeader = String(req.headers.origin || '');
          if (originHeader !== expectedOrigin) {
            res.writeHead(403, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ ok: false }));
            return;
          }
          const chunks = [];
          let totalBytes = 0;
          let tooLarge = false;
          req.on('data', (chunk) => {
            if (tooLarge) return;
            totalBytes += chunk.length;
            if (totalBytes > MAX_COMPLETE_BODY_BYTES) {
              tooLarge = true;
              // Pause instead of destroying: the 413 must stay readable by the
              // caller. The socket is torn down only after the response has
              // been fully flushed (res.end callback), never before.
              req.pause();
              res.writeHead(413, {
                'Content-Type': 'application/json',
                'Connection': 'close',
              });
              res.end(JSON.stringify({ ok: false }), () => {
                req.destroy();
              });
              return;
            }
            chunks.push(chunk);
          });
          req.on('end', () => {
            if (tooLarge) {
              // The 413 was already written and flushed from the data handler.
              return;
            }
            if (settled) {
              res.writeHead(410, {
                'Content-Type': 'application/json',
                'Cache-Control': 'no-store',
                'Connection': 'close',
              });
              res.end(JSON.stringify({ ok: false }));
              return;
            }
            let payload;
            try {
              payload = JSON.parse(Buffer.concat(chunks).toString('utf8'));
            } catch {
              res.writeHead(400, { 'Content-Type': 'application/json', 'Connection': 'close' });
              res.end(JSON.stringify({ ok: false }));
              return;
            }
            if (!payload || typeof payload !== 'object' || Array.isArray(payload)) {
              res.writeHead(400, { 'Content-Type': 'application/json', 'Connection': 'close' });
              res.end(JSON.stringify({ ok: false }));
              return;
            }
            const state = typeof payload.state === 'string' ? payload.state : '';
            if (!constantTimeEqual(state, expectedState)) {
              res.writeHead(403, { 'Content-Type': 'application/json' });
              res.end(JSON.stringify({ ok: false }));
              return;
            }
            if (payload.error !== undefined && typeof payload.error !== 'string') {
              res.writeHead(400, { 'Content-Type': 'application/json', 'Connection': 'close' });
              res.end(JSON.stringify({ ok: false }));
              return;
            }
            const idToken = typeof payload.idToken === 'string' ? payload.idToken.trim() : '';
            const error = typeof payload.error === 'string' ? payload.error.trim() : '';
            const accepted = Boolean(idToken);
            // Only access_denied means the user backed out at Google; provider
            // or network errors are failures, not cancellations.
            const cancelled = !accepted && error === 'access_denied';
            res.writeHead(200, {
              'Content-Type': 'application/json',
              'Cache-Control': 'no-store',
              'Connection': 'close',
            });
            res.end(JSON.stringify({
              ok: true,
              accepted,
              error: accepted ? null : (cancelled ? 'cancelled' : 'failed'),
            }));
            // Settle now that the validated result is written. Waiting for the
            // response flush callback would drop a completed sign-in whenever
            // the browser tab closes before reading the reply. server.close()
            // stops new connections only; this socket still finishes flushing.
            try {
              onFocusWindow();
            } catch {
              // Ignore focus errors cleanly.
            }
            if (idToken) {
              finish(null, idToken);
            } else {
              finish(new Error(cancelled ? 'GOOGLE_CANCELLED' : 'GOOGLE_FAILED'), null);
            }
          });
          return;
        }

        res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
        res.end('Not found');
      });

      const finish = (err, token) => {
        if (settled) return;
        settled = true;
        if (timer) {
          clearTimeout(timer);
          timer = null;
        }
        if (activeSession && activeSession.server === server) {
          activeSession = null;
        }
        try {
          // Stop accepting new connections; existing ones are closed by the
          // unref()ed cleanup timer below instead of synchronously here, so a
          // client can still finish reading the 200 OK we just wrote.
          server.close();
        } catch {
          // Ignore server close errors cleanly.
        }
        // Bound the teardown of idle keep-alive sockets: Connection: close makes
        // well-behaved clients disconnect immediately, and this timer only
        // reaps whatever lingers. unref() keeps it from holding the event loop.
        const cleanup = setTimeout(() => {
          try {
            server.closeAllConnections?.();
          } catch {
            // Ignore close errors cleanly.
          }
        }, 500);
        if (typeof cleanup.unref === 'function') cleanup.unref();
        if (err) reject(err);
        else resolve(token);
      };

      activeSession = { server, finish };

      server.on('error', () => {
        finish(new Error('GOOGLE_UNAVAILABLE'), null);
      });

      server.listen(0, '127.0.0.1', () => {
        if (settled) {
          // The flow was cancelled before the bind completed; release it.
          try {
            server.close();
          } catch {
            // Ignore server close errors cleanly.
          }
          return;
        }
        const addr = server.address();
        const port = addr && typeof addr === 'object' ? addr.port : 0;
        if (!port || port < 1024 || port > 65535) {
          finish(new Error('GOOGLE_UNAVAILABLE'), null);
          return;
        }
        expectedHost = `127.0.0.1:${port}`;
        expectedOrigin = `http://${expectedHost}`;
        expectedState = `desk.${port}.${csrfHex}.${relayHex}`;

        const authUrl = new URL(GOOGLE_OAUTH_URL);
        authUrl.searchParams.set('client_id', cleanClientId);
        authUrl.searchParams.set('redirect_uri', cleanRedirectUri);
        authUrl.searchParams.set('response_type', 'id_token');
        authUrl.searchParams.set('scope', 'openid email profile');
        authUrl.searchParams.set('nonce', cleanNonce);
        authUrl.searchParams.set('state', expectedState);
        authUrl.searchParams.set('prompt', 'select_account');

        timer = setTimeout(() => {
          finish(new Error('GOOGLE_CANCELLED'), null);
        }, timeoutMs);

        // Open a same-origin start page first so the system-browser tab records the
        // pending loopback flow in its own sessionStorage; the page then replaces
        // itself with Google's consent URL. A direct Google link could not mark the tab.
        let launchUrl = authUrl.toString();
        try {
          const startUrl = new URL(cleanRedirectUri);
          if (startUrl.protocol === 'https:') {
            startUrl.hash = `nexachat-desktop-oauth=${Buffer.from(launchUrl, 'utf8').toString('base64url')}`;
            launchUrl = startUrl.toString();
          }
        } catch {
          // Fall back to opening Google directly when the return URI cannot carry the marker.
        }

        try {
          Promise.resolve(openExternal(launchUrl)).catch(() => {
            finish(new Error('GOOGLE_UNAVAILABLE'), null);
          });
        } catch {
          // A synchronous browser-launch failure must reject the flow instead
          // of escaping the listen callback as an uncaught exception.
          finish(new Error('GOOGLE_UNAVAILABLE'), null);
        }
      });
    });
  }

  return {
    acquireGoogleOidcToken,
    cancelActive,
    hasActive: () => Boolean(activeSession),
  };
}

module.exports = {
  GOOGLE_OAUTH_URL,
  STATE_PATTERN,
  createDesktopGoogleOAuthManager,
};
