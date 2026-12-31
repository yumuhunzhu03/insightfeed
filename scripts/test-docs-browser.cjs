'use strict';
// Run against an isolated loopback test app only. Never enter a real token.
const {chromium}=require(process.env.PLAYWRIGHT_CORE || 'playwright-core'), assert=require('node:assert/strict');
(async()=>{
const base=process.env.QA_URL, token=process.env.INSIGHTFEED_ADMIN_TOKEN;
assert(base && new URL(base).hostname==='127.0.0.1'&& token?.startsWith('synthetic-round2-browser-'));
const browser=await chromium.launch({executablePath:process.env.QA_CHROME,headless:true,args:['--no-first-run','--disable-background-networking','--disable-component-update','--disable-sync','--no-default-browser-check']});
try {
const context=await browser.newContext();
let external=0, goodSpec=0, deniedSpec=0, apiAuthenticated=0;
await context.route('**/*', async route=>{if(new URL(route.request().url()).origin!==base){external++; await route.abort();}else await route.continue();});
const page=await context.newPage();
page.on('response',response=>{const url=new URL(response.url()); if(url.pathname==='/v3/api-docs') {if(response.status()===200)goodSpec++;if(response.status()===401)deniedSpec++;}if(url.pathname==='/api/sources'&&response.status()===200&&response.request().headers().authorization===`Bearer ${token}`)apiAuthenticated++;});
await page.goto(base); await page.getByRole('link',{name:'API docs'}).click();
assert.equal(new URL(page.url()).pathname,'/api-docs.html');
await page.locator('#docs-token').fill('bad-fixture'); await page.getByRole('button',{name:'Open API documentation'}).click();
await page.getByText('Administrator token was rejected',{exact:true}).waitFor();
await page.locator('#docs-token').fill(token); await page.getByRole('button',{name:'Open API documentation'}).click();
await page.getByText('Authenticated for this page only.',{exact:false}).waitFor();
await page.locator('.swagger-ui .opblock.opblock-get').first().waitFor();
const operation = page.locator('.opblock.opblock-get').filter({has:page.locator('.opblock-summary-path[data-path="/api/sources"]')});
assert.equal(await operation.count(),1);
await operation.locator('.opblock-summary').click();
await operation.getByRole('button',{name:'Try it out'}).click();
const responsePromise=page.waitForResponse(response=>response.url()===base+'/api/sources'&&response.status()===200);
await operation.getByRole('button',{name:'Execute'}).click();
await responsePromise;
assert.equal(await page.locator('#docs-token').inputValue(),'');
assert.equal(await page.evaluate(()=>localStorage.length+sessionStorage.length),0);
assert(!(await page.locator('body').innerText()).includes(token));
assert(!page.url().includes(token)); assert(goodSpec===1&&deniedSpec===1); assert(apiAuthenticated>=1); assert.equal(external,0);
await page.getByRole('button',{name:'Forget token and close documentation'}).click(); await page.locator('#docs-token').waitFor();
assert.equal(await page.locator('.swagger-ui .opblock').count(),0);
console.log('Actual browser: homepage docs link, rejected token, authorized Swagger spec, authenticated Try it out GET, no storage/URL token or off-origin requests, forget/reload PASS');
}finally{await browser.close();}
})().catch(e=>{console.error(e.message);process.exitCode=1});
