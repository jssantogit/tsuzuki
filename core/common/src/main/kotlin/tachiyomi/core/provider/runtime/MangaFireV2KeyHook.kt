package tachiyomi.core.provider.runtime

/**
 * Page scripts that capture MangaFire signing material from SubtleCrypto.
 * The document-start hook must run before the site script imports its keys.
 * Status snapshots never include key bytes.
 */
object MangaFireV2KeyHook {
    const val DOCUMENT_START = """
        (function () {
          if (window.__tsuzukiMf) return;
          var state = {
            subtle: !!(window.crypto && window.crypto.subtle && window.SubtleCrypto),
            calls: 0,
            keys: {},
            prefix: null
          };
          window.__tsuzukiMf = state;
          function rememberVrf(url) {
            try {
              var parsed = new URL(url, location.href);
              var vrf = parsed.searchParams.get('vrf');
              if (vrf) state.prefix = String(vrf).split('.')[0];
            } catch (e) {}
          }
          if (state.subtle) {
            var original = SubtleCrypto.prototype.importKey;
            SubtleCrypto.prototype.importKey = function (format, keyData, algorithm) {
              state.calls += 1;
              try {
                var name = algorithm && algorithm.name ? algorithm.name : String(algorithm || '');
                var bytes;
                if (keyData instanceof ArrayBuffer) bytes = new Uint8Array(keyData);
                else if (keyData && keyData.buffer) {
                  bytes = new Uint8Array(keyData.buffer, keyData.byteOffset || 0, keyData.byteLength);
                } else bytes = new Uint8Array(keyData);
                var hex = '';
                for (var i = 0; i < bytes.length; i++) {
                  hex += bytes[i].toString(16).padStart(2, '0');
                }
                if (name) state.keys[name] = hex;
              } catch (e) {}
              return original.apply(this, arguments);
            };
          }
          var originalFetch = window.fetch;
          if (originalFetch) {
            window.fetch = function (input, init) {
              try {
                rememberVrf(typeof input === 'string' ? input : (input && input.url));
              } catch (e) {}
              return originalFetch.apply(this, arguments);
            };
          }
        })();
    """

    const val STATUS = """
        (function () {
          var state = window.__tsuzukiMf || {};
          var keys = state.keys || {};
          return JSON.stringify({
            subtle: !!state.subtle,
            calls: state.calls || 0,
            hmac: !!keys.HMAC,
            aes: !!keys['AES-GCM'],
            prefix: !!state.prefix,
            bridge: typeof bridge !== 'undefined'
          });
        })();
    """

    const val TRIGGER = """
        (async function () {
          try {
            var state = window.__tsuzukiMf;
            if (!state) return 'NO_HOOK';
            if (!state.subtle) return 'SUBTLE_MISSING';
            var scripts = Array.prototype.map.call(document.scripts, function (script) {
              return script.src || '';
            });
            var script = scripts.filter(function (src) {
              return /\/polyfill-[^\/]+\.js/.test(src);
            })[0];
            if (script) {
              var site = await import(script);
              var sign = Object.values(site).find(function (value) {
                return typeof value === 'function' && value.length === 2;
              });
              if (sign) {
                var result = await sign(
                  { url: location.origin + '/api/v2/me' },
                  function (config) { return config.url; }
                );
                var signed = result && result.url ? result.url : '';
                var vrf = new URL(signed, location.href).searchParams.get('vrf');
                if (vrf) state.prefix = String(vrf).split('.')[0];
              }
            }
            if (!state.prefix) {
              await fetch(location.origin + '/api/v2/titles?limit=1', {
                headers: { Accept: 'application/json' }
              });
            }
            return 'TRIGGERED';
          } catch (e) {
            return 'TRIGGER_FAILED';
          }
        })();
    """

    const val PUBLISH = """
        (function () {
          var state = window.__tsuzukiMf || {};
          var keys = state.keys || {};
          if (!state.prefix || !keys.HMAC || !keys['AES-GCM'] || typeof bridge === 'undefined') {
            return 'NOT_READY';
          }
          bridge.postMessage(JSON.stringify({
            prefix: state.prefix,
            sign: keys.HMAC,
            data: keys['AES-GCM']
          }));
          return 'PUBLISHED';
        })();
    """
}
