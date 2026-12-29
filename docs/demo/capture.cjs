'use strict';

// Capture the production frontend with deterministic local API fixtures. No Docker,
// database, admin credentials, RSS URL or model key is used by this script.
const assert = require('node:assert/strict');
const { createServer } = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const { chromium } = require('playwright');

const root = path.resolve(__dirname, '../..');
const staticDir = path.join(root, 'src/main/resources/static');
const output = process.argv[2] ? path.resolve(process.argv[2]) : path.join(root, 'docs/assets');
const date = '2026-12-29';
const sourceNames = ['Engineering Desk · fixture', 'Field Notes · fixture'];

function article(id, sourceId, title, excerpt, aiSummary, tags) {
  return {
    id, sourceId, sourceName: sourceNames[sourceId - 1], title,
    url: 'https://example.invalid/articles/' + id,
    publishedAt: date + 'T10:00:00Z', fetchedAt: date + 'T11:00:00Z',
    excerpt, aiSummary, tags,
  };
}

const initial = [
  article(3, 1, 'When two feeds link to the same release', 'A synthetic release note appears twice in the input feed; only the first copy belongs in the reading list.', null, []),
  article(2, 2, 'Reading a noisy feed in three lines', 'The demo article compares a raw entry with an edited digest.', 'Illustrative summary: Group repeated updates by topic and keep the original link. Readers can scan the change before opening the full article.', ['curation', 'reading', 'summaries']),
  article(1, 1, 'A quiet day is still a useful digest', 'This fixture entry illustrates how a source name, date and excerpt appear when no AI enrichment exists.', null, []),
];
const fresh = article(4, 2, 'The morning feed adds a release note', 'This synthetic entry appears only after the first simulated refresh. Repeating the refresh leaves the list unchanged.', null, []);

async function run() {
  const files = new Map([['/', ['index.html', 'text/html']], ['/styles.css', ['styles.css', 'text/css']], ['/app.js', ['app.js', 'application/javascript']]]);
  const server = createServer((req, res) => {
    const asset = files.get(req.url);
    if (req.method !== 'GET' || !asset) {
      res.writeHead(404); res.end(); return;
    }
    res.writeHead(200, {'Content-Type': asset[1] + '; charset=utf-8', 'Cache-Control': 'no-store'});
    res.end(fs.readFileSync(path.join(staticDir, asset[0])));
  });
  await new Promise((resolve, reject) => { server.once('error', reject); server.listen(0, '127.0.0.1', resolve); });
  const base = 'http://127.0.0.1:' + server.address().port;
  let browser;
  try {
    browser = await chromium.launch({ ...(process.env.CHROMIUM_PATH ? {executablePath: process.env.CHROMIUM_PATH} : {}) });
    const ctx = await browser.newContext({ viewport: { width: 1120, height: 630 }, deviceScaleFactor: 2, locale: 'en-US', timezoneId: 'UTC', serviceWorkers: 'block' });
    const page = await ctx.newPage();
    const errors = [], rejectedUrls = [];
    let articles = [...initial], refreshes = 0, promptCount = 0;
    page.on('pageerror', err => errors.push(err.message));
    page.on('dialog', dialog => {
      promptCount++;
      if (dialog.type() !== 'prompt' || !dialog.message().includes('administrator token')) return dialog.dismiss();
      // Unusable in production. The request is handled by the browser fixture below.
      return dialog.accept('fixture');
    });
    await ctx.route('**/*', async route => {
      const request = route.request();
      const url = new URL(request.url());
      if (url.origin !== base) { rejectedUrls.push(url.origin); return route.abort('blockedbyclient'); }
      const p = url.pathname;
      const json = body => route.fulfill({json: body, headers: {'Cache-Control': 'no-store'}});
      if (files.has(p)) return route.continue();
      if (p === '/favicon.ico') return route.fulfill({status: 204});
      if (p === '/api/articles' && request.method() === 'GET') {
        const tag = url.searchParams.get('tag'), keyword = (url.searchParams.get('keyword') || '').toLowerCase();
        const content = articles.filter(a => (!tag || a.tags.includes(tag)) && (!keyword || (a.title + ' ' + a.excerpt).toLowerCase().includes(keyword)));
        return json({ content, totalElements: content.length, number: 0, totalPages: content.length ? 1 : 0, first: true, last: true });
      }
      if (p === '/api/sources/fetch-all' && request.method() === 'POST') {
        if (request.headers().authorization !== 'Bearer fixture') return route.fulfill({status: 401});
        const first = ++refreshes === 1;
        if (first) articles.unshift(fresh);
        return json([
          {sourceId: 1, sourceName: sourceNames[0], fetchedCount: 1, newCount: 0, skippedCount: 1, error: null},
          {sourceId: 2, sourceName: sourceNames[1], fetchedCount: 2, newCount: first ? 1 : 0, skippedCount: first ? 1 : 2, error: null},
        ]);
      }
      if (p === '/api/digest/daily' && request.method() === 'GET') {
        return json({date, totalCount: articles.length, articles,
          topTags: ['curation', 'reading', 'summaries'].map(tag => ({tag, count: 1})),
          sources: sourceNames.map(sourceName => ({sourceName, count: articles.filter(a => a.sourceName === sourceName).length}))});
      }
      rejectedUrls.push(p); return route.abort('blockedbyclient');
    });
    fs.mkdirSync(output, {recursive: true});
    await page.goto(base + '/', {waitUntil: 'networkidle'});
    const cards = page.locator('#article-list .card');
    await page.getByText('Showing 3 of 3 articles.', {exact: true}).waitFor();
    assert.equal(await cards.count(), 3);
    await page.screenshot({path: path.join(output, 'news-home.png'), fullPage: true, animations: 'disabled'});

    const refresh = page.getByRole('button', {name: 'Fetch latest'});
    await refresh.click();
    await page.getByText('Fetch complete: 1 new, 2 skipped (duplicates) across 2 source(s).', {exact: true}).waitFor();
    assert.equal(await cards.count(), 4);
    assert.equal(await cards.first().locator('h2').innerText(), fresh.title);
    await page.screenshot({path: path.join(output, 'rss-fetch.png'), fullPage: true, animations: 'disabled'});

    await refresh.click();
    await page.getByText('Fetch complete: 0 new, 3 skipped (duplicates) across 2 source(s).', {exact: true}).waitFor();
    assert.equal(await cards.count(), 4);
    assert.equal(refreshes, 2);
    assert.equal(promptCount, 1);

    await page.getByRole('button', {name: 'curation', exact: true}).click();
    await page.getByText('Showing 1 of 1 articles.', {exact: true}).waitFor();
    assert.equal(await page.locator('#active-tag').innerText(), 'curation');
    const summary = cards.first();
    assert.equal(await summary.locator('.summary-label').textContent(), 'AI summary');
    assert.match(await summary.locator('.card-summary').innerText(), /^Illustrative summary:/);
    assert.equal(await summary.locator('.tag-chip').count(), 3);
    await page.setViewportSize({width: 520, height: 760});
    await summary.screenshot({path: path.join(output, 'summary-card.png'), animations: 'disabled'});

    await page.getByRole('button', {name: 'Clear', exact: true}).click();
    await page.getByText('Showing 4 of 4 articles.', {exact: true}).waitFor();
    await page.getByRole('searchbox').fill('quiet');
    await page.getByRole('button', {name: 'Search', exact: true}).click();
    await page.getByText('Showing 1 of 1 articles.', {exact: true}).waitFor();
    assert.match(await cards.first().locator('h2').innerText(), /quiet day/);
    await page.getByRole('button', {name: 'Daily digest', exact: true}).click();
    await page.getByText('4 articles today', {exact: true}).waitFor();
    assert.equal(await page.locator('#digest-list .card').count(), 4);
    assert.deepEqual(errors, []);
    assert.deepEqual(rejectedUrls, []);
    console.log('PASS: actual static frontend; list 3 → 4, two fixture RSS refreshes, summary/3 tags, filter, search, daily digest. No external requests.');
  } finally {
    try { if (browser) await browser.close(); }
    finally { await new Promise(resolve => server.close(resolve)); }
  }
}
run().catch(error => { console.error(error.message); process.exitCode = 1; });
