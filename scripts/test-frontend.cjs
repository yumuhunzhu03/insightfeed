'use strict';
// No browser, network or dependencies: reproduce overlapping search replies.
const assert = require('assert/strict');
const fs = require('fs');
const vm = require('vm');
class Element {
  constructor() {
    this.children = []; this.childNodes = this.children; this.textContent = '';
    this.classList = { toggle() {}, add() {}, remove() {} }; this.hidden = false;
  }
  append(...children) { this.children.push(...children); }
  replaceChildren(...children) { this.children.splice(0, this.children.length, ...children); }
  setAttribute() {}
  addEventListener() {}
}
const elements = new Map();
const document = {
  getElementById(id) { if (!elements.has(id)) elements.set(id, new Element()); return elements.get(id); },
  createElement() { return new Element(); }
};
const calls = [];
const context = vm.createContext({ document, URL, URLSearchParams, AbortController, Date,
  window: { prompt() { return null; } },
  fetch(url, options) { return new Promise(resolve => calls.push({ url, options, resolve })); }
});
vm.runInContext(fs.readFileSync('src/main/resources/static/app.js', 'utf8'), context);
async function verify() {
  assert.equal(calls.length, 1);
  const latest = vm.runInContext('state.keyword = "new"; loadArticles();', context);
  assert.equal(calls.length, 2);
  assert.equal(calls[0].options.signal.aborted, true);
  calls[1].resolve({ ok: true, json: async () => ({
    content: [{ title: 'New visible result', url: 'https://example.com/news' }],
    number: 0, totalPages: 1, totalElements: 1, first: true, last: true
  }) });
  await latest;
  assert.equal(elements.get('status').textContent, 'Showing 1 of 1 articles.');
  // Simulate a server ignoring cancellation and returning the superseded request late.
  calls[0].resolve({ ok: true, json: async () => ({
    content: [], number: 0, totalPages: 0, totalElements: 0
  }) });
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(elements.get('status').textContent, 'Showing 1 of 1 articles.');
  console.log('Frontend search cancellation and stale response regression PASS');
}
verify().catch(e => { console.error(e); process.exitCode = 1; });
