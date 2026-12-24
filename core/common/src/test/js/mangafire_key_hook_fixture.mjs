import { webcrypto } from 'node:crypto';
import { readFileSync } from 'node:fs';

const hook = readFileSync(process.argv[2], 'utf8');

function installBrowser() {
  const listeners = new Map();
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
    scripts: [{ src: 'https://mangafire.to/assets/polyfill-fixture.js' }],
  };
  globalThis.addEventListener = (name, listener) => {
    const list = listeners.get(name) || [];
    list.push(listener);
    listeners.set(name, list);
  };
  globalThis.dispatch = (name) => {
    for (const listener of listeners.get(name) || []) listener();
  };
}

async function importFixtureKey() {
  const key = new Uint8Array(32).fill(0x11);
  await crypto.subtle.importKey('raw', key, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  const data = new Uint8Array(32).fill(0x22);
  await crypto.subtle.importKey('raw', data, 'AES-GCM', false, ['decrypt']);
  window.__tsuzukiMf.prefix = 'site';
}

installBrowser();

// The fixture imports keys only after the page event, matching a lazy site script.
let armed = false;
addEventListener('mf-ready', () => { armed = true; });

eval(hook);
if (!window.__tsuzukiMf || window.__tsuzukiMf.calls !== 0) {
  console.error('hook did not install before the lazy import');
  process.exit(1);
}

dispatch('mf-ready');
if (!armed) {
  console.error('fixture event did not arm the lazy import');
  process.exit(1);
}
await importFixtureKey();

const state = window.__tsuzukiMf;
if (state.calls < 2 || !state.keys.HMAC || !state.keys['AES-GCM'] || state.prefix !== 'site') {
  console.error('document-start hook missed the lazy importKey calls');
  process.exit(1);
}

// Installing the hook after the import must not see those earlier calls.
installBrowser();
const early = new Uint8Array(32).fill(0x11);
await crypto.subtle.importKey('raw', early, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
eval(hook);
if ((window.__tsuzukiMf?.calls || 0) !== 0) {
  console.error('late hook unexpectedly observed earlier imports');
  process.exit(1);
}

console.log(JSON.stringify({ status: 'PASSED', calls: state.calls }));
