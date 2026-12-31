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
  window: { prompt() { return "fixture"; } },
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

  const refresh = vm.runInContext('fetchLatest()', context);
  assert.equal(calls.length, 3);
  assert.equal(calls[2].url, '/api/sources/fetch-all');
  calls[2].resolve({ok:true,status:200,headers:{get:()=> '2'},json:async()=>[
    {newCount:3,duplicateCount:2,invalidCount:1,truncatedCount:4,failedCount:0,sourceStatus:'PARTIAL',error:'deadline'},
    {newCount:0,duplicateCount:0,invalidCount:0,truncatedCount:0,failedCount:0,sourceStatus:'DEFERRED',error:'busy'}
  ]});
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(calls.length, 4);
  calls[3].resolve({ok:true,json:async()=>({content:[],number:0,totalPages:0,totalElements:0,first:true,last:true})});
  await refresh;
  assert.match(elements.get('status').textContent,/3 new, 2 duplicate\(s\), 1 invalid, 4 deferred/);
  assert.match(elements.get('status').textContent,/2 source\(s\) deferred/);
  assert.match(elements.get('status').textContent,/across 1 attempted source/);
  assert.match(elements.get('status').textContent,/1 source\(s\) partially processed/);
  assert.doesNotMatch(elements.get('status').textContent,/source\(s\) failed/);
  console.log('Frontend search cancellation and stale response regression PASS; accurate fetch counters PASS');

}
verify().catch(e => { console.error(e); process.exitCode = 1; });
