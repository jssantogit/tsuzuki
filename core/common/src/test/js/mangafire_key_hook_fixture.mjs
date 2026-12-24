import { webcrypto } from 'node:crypto';
import { readFileSync } from 'node:fs';

const hook = readFileSync(process.argv[2], 'utf8');
const triggerSource = readFileSync(process.argv[3], 'utf8');
const publish = readFileSync(process.argv[4], 'utf8');
const statusSource = readFileSync(process.argv[5], 'utf8');

function installBrowser() {
  delete globalThis.__tsuzukiMf;
  globalThis.window = globalThis;
  globalThis.location = { href: 'https://mangafire.to/', origin: 'https://mangafire.to' };
  if (!globalThis.crypto?.subtle) globalThis.crypto = webcrypto;
  if (!globalThis.SubtleCrypto) globalThis.SubtleCrypto = globalThis.crypto.SubtleCrypto;
  globalThis.bridge = {
    messages: [],
    postMessage(payload) { this.messages.push(payload); },
  };
  globalThis.document = {
    scripts: [],
    querySelectorAll(selector) {
      if (selector !== 'link[rel="modulepreload"][href]') return [];
      return [{ href: 'https://mangafire.to/assets/polyfill-fixture.js', getAttribute() { return this.href; } }];
    },
  };
  globalThis.performance = { getEntriesByType() { return []; } };
  globalThis.fetch = async () => ({ status: 403 });
  function XMLHttpRequest() {
    this.listeners = {};
    this.responseURL = '';
  }
  XMLHttpRequest.prototype.open = function (_method, url) { this._url = url; };
  XMLHttpRequest.prototype.addEventListener = function (name, listener) {
    this.listeners[name] = listener;
  };
  XMLHttpRequest.prototype.send = function () {
    this.responseURL = this._url;
    if (this.listeners.load) this.listeners.load.call(this);
  };
  globalThis.XMLHttpRequest = XMLHttpRequest;
}

async function importKeys() {
  const key = new Uint8Array(32).fill(0x11);
  await crypto.subtle.importKey('raw', key, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  const data = new Uint8Array(32).fill(0x22);
  await crypto.subtle.importKey('raw', data, 'AES-GCM', false, ['decrypt']);
}

function fail(message) {
  console.error(message);
  process.exit(1);
}

installBrowser();
eval(hook);
if (!window.__tsuzukiMf || window.__tsuzukiMf.calls !== 0) fail('hook did not install');

await importKeys();
const xhr = new XMLHttpRequest();
xhr.open('GET', 'https://mangafire.to/api/v2/titles?limit=1&vrf=pfx.1.abcd');
xhr.send();
if (window.__tsuzukiMf.prefix !== 'pfx') fail('XHR hook did not capture the prefix');

window.__tsuzukiImport = async () => ({
  sign(config, next) {
    const url = new URL(next(config));
    url.searchParams.set('vrf', 'abc.1.signature');
    return { url: url.toString() };
  },
});
const trigger = eval(triggerSource);
const ok = await trigger;
if (ok !== 'OK') fail('trigger did not return OK: ' + ok);
if (window.__tsuzukiMf.prefix !== 'abc') fail('trigger did not read vrf from the signer');
if (window.__tsuzukiMf.scriptFrom !== 'PASSED') fail('trigger did not use the passed script URL');

const ready = JSON.parse(eval(statusSource));
if (ready.bridge !== true || ready.bridgeFn !== true) fail('status did not report a callable bridge');
const published = eval(publish);
if (published !== 'PUBLISHED') fail('publish did not send the captured material');
if (bridge.messages.length !== 1) fail('bridge did not receive the payload');
const payload = JSON.parse(bridge.messages[0]);
if (payload.prefix !== 'abc' || !payload.sign || !payload.data) fail('published payload is incomplete');

installBrowser();
eval(hook);
await importKeys();
window.__tsuzukiMf.prefix = 'abc';
delete bridge.postMessage;
const missingFn = JSON.parse(eval(statusSource));
if (missingFn.bridge !== true || missingFn.bridgeFn !== false) {
  fail('status did not report a missing postMessage');
}
if (eval(publish) !== 'BRIDGE_MISSING') fail('publish did not fail fast without postMessage');

installBrowser();
eval(hook);
await importKeys();
window.__tsuzukiMf.prefix = 'abc';
bridge.postMessage = function () { throw new Error('bridge.postMessage is not a function'); };
if (eval(publish) !== 'BRIDGE_CALL_FAILED') fail('publish did not catch a bridge call failure');

installBrowser();
eval(hook);
const preloadTrigger = triggerSource.replace(
  'https://mangafire.to/assets/polyfill-fixture.js',
  '',
);
window.__tsuzukiImport = async () => ({
  sign(config, next) {
    const url = new URL(next(config));
    url.searchParams.set('vrf', 'mod.1.signature');
    return { url: url.toString() };
  },
});
const preload = await eval(preloadTrigger);
if (preload !== 'OK' || window.__tsuzukiMf.scriptFrom !== 'MODULEPRELOAD') {
  fail('modulepreload fallback failed: ' + preload + ' ' + window.__tsuzukiMf.scriptFrom);
}

installBrowser();
eval(hook);
document.querySelectorAll = () => [];
window.__tsuzukiImport = async () => ({});
const missing = await eval(preloadTrigger);
if (missing !== 'NO_SCRIPT') fail('expected NO_SCRIPT, got ' + missing);

installBrowser();
eval(hook);
window.__tsuzukiImport = async () => ({ notASigner() {} });
const noExport = await eval(preloadTrigger);
if (noExport !== 'NO_SIGN_EXPORT') fail('expected NO_SIGN_EXPORT, got ' + noExport);

installBrowser();
eval(hook);
window.__tsuzukiImport = async () => ({
  sign(_config, _next) { throw new Error('sign failed'); },
});
const signFailed = await eval(preloadTrigger);
if (signFailed !== 'SIGN_FAILED') fail('expected SIGN_FAILED, got ' + signFailed);

const output = JSON.stringify({ status: 'PASSED', calls: 2 });
if (output.includes('11'.repeat(32))) fail('fixture output leaked key bytes');
console.log(output);
