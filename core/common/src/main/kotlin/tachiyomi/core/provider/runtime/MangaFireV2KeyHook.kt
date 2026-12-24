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
            prefix: null,
            trigger: null,
            scriptFrom: null
          };
          window.__tsuzukiMf = state;
          function rememberVrf(url) {
            try {
              if (!url) return;
              var parsed = new URL(String(url), location.href);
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
                if (typeof input === 'string') rememberVrf(input);
                else if (input && typeof input.url === 'string') rememberVrf(input.url);
                else if (input && typeof input.href === 'string') rememberVrf(input.href);
              } catch (e) {}
              return originalFetch.apply(this, arguments);
            };
          }
          if (window.XMLHttpRequest && XMLHttpRequest.prototype) {
            var originalOpen = XMLHttpRequest.prototype.open;
            XMLHttpRequest.prototype.open = function (method, url) {
              try { rememberVrf(url); } catch (e) {}
              this.addEventListener('load', function () {
                try { rememberVrf(this.responseURL); } catch (e) {}
              });
              return originalOpen.apply(this, arguments);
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
            bridge: typeof bridge !== 'undefined',
            bridgeFn: typeof bridge !== 'undefined' && typeof bridge.postMessage === 'function',
            trigger: state.trigger || null,
            scriptFrom: state.scriptFrom || null
          });
        })();
    """

    fun trigger(scriptUrl: String): String {
        require(SAFE_SCRIPT.matches(scriptUrl)) { "MangaFire signing script URL is invalid" }
        return TRIGGER.replace("PASSED_SCRIPT", scriptUrl)
    }

    const val PUBLISH = """
        (function () {
          var state = window.__tsuzukiMf || {};
          var keys = state.keys || {};
          if (!state.prefix || !keys.HMAC || !keys['AES-GCM'] || typeof bridge === 'undefined') {
            return 'NOT_READY';
          }
          if (typeof bridge.postMessage !== 'function') {
            return 'BRIDGE_MISSING';
          }
          try {
            bridge.postMessage(JSON.stringify({
              prefix: state.prefix,
              sign: keys.HMAC,
              data: keys['AES-GCM']
            }));
            return 'PUBLISHED';
          } catch (e) {
            return 'BRIDGE_CALL_FAILED';
          }
        })();
    """

    private val SAFE_SCRIPT = Regex("""https://\S+/polyfill-\S+\.js""")

    private const val TRIGGER = """
        (async function () {
          var state = window.__tsuzukiMf;
          function finish(reason) {
            if (state) state.trigger = reason;
            return reason;
          }
          try {
            if (!state) return 'NO_HOOK';
            if (!state.subtle) return 'SUBTLE_MISSING';
            var pattern = /\/polyfill-[^\/]+\.js/;
            var found = null;
            var source = null;
            var passed = "PASSED_SCRIPT";
            if (passed && pattern.test(passed)) {
              found = passed;
              source = 'PASSED';
            }
            if (!found) {
              var scripts = Array.prototype.map.call(document.scripts || [], function (script) {
                return script.src || '';
              });
              found = scripts.filter(function (src) { return pattern.test(src); })[0] || null;
              if (found) source = 'SCRIPT';
            }
            if (!found) {
              var links = document.querySelectorAll
                ? document.querySelectorAll('link[rel="modulepreload"][href]')
                : [];
              for (var i = 0; i < links.length; i++) {
                var href = links[i].href || links[i].getAttribute('href') || '';
                if (pattern.test(href)) {
                  found = href;
                  source = 'MODULEPRELOAD';
                  break;
                }
              }
            }
            if (!found && window.performance && performance.getEntriesByType) {
              var entries = performance.getEntriesByType('resource') || [];
              for (var j = 0; j < entries.length; j++) {
                var name = entries[j] && entries[j].name ? entries[j].name : '';
                if (pattern.test(name)) {
                  found = name;
                  source = 'RESOURCE';
                  break;
                }
              }
            }
            if (state) state.scriptFrom = source;
            if (!found) return finish('NO_SCRIPT');
            var loader = window.__tsuzukiImport || function (url) { return import(url); };
            var site = await loader(found);
            var sign = Object.values(site).find(function (value) {
              return typeof value === 'function' && value.length === 2;
            });
            if (!sign) return finish('NO_SIGN_EXPORT');
            var result = await sign(
              { url: location.origin + '/api/v2/me' },
              function (config) { return config.url; }
            );
            var signed = result && result.url ? result.url : '';
            var vrf = new URL(signed, location.href).searchParams.get('vrf');
            if (!vrf) return finish('SIGN_FAILED');
            state.prefix = String(vrf).split('.')[0];
            return finish('OK');
          } catch (e) {
            return finish('SIGN_FAILED');
          }
        })();
    """
}
