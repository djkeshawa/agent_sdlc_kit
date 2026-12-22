// Supplementary checks, kept separate from the pre-trial test and fault scores.
const { chromium } = require(process.env.PLAYWRIGHT || 'playwright');
const { pathToFileURL } = require('node:url');
const path = require('node:path');
const fs = require('node:fs/promises');

async function observe(project, output, size) {
  const browser = await chromium.launch({executablePath: process.env.CHROME, headless: true});
  const errors = [], requests = [], focus = {};
  try {
    const page = await browser.newPage({offline: true});
    page.on('pageerror', e => errors.push(e.message));
    page.on('request', r => { if (/^https?:/.test(r.url())) requests.push(r.resourceType()); });
    const url = pathToFileURL(path.resolve(project, 'index.html')).href;
    await fs.mkdir(output, {recursive: true});
    await page.goto(url);
    for (const width of [1280, 320]) {
      await page.setViewportSize({width, height: 820});
      await page.screenshot({path: path.join(output, width + '.png')});
    }
    for (let i = 0; i < 8 && Object.keys(focus).length < 3; i++) {
      await page.keyboard.press('Tab');
      const [id, outline, shadow] = await page.evaluate(() => {
        const e = document.activeElement, style = getComputedStyle(e);
        return [e.id, style.outline, style.boxShadow];
      });
      if (['search', 'status', 'reset'].includes(id)) focus[id] = {outline, shadow};
    }
    // A getter distinguishes a single data read from repeated access after filtering.
    await page.addInitScript(() => {
      window.reads = 0;
      Object.defineProperty(window, 'items', {configurable: true, get() {
        window.reads++;
        return [{id:'r7', title:'Dispatch', status:'open'}, {id:'r9', title:'Packed', status:'done'}];
      }});
    });
    await page.reload();
    await page.fill('#search', 'absent');
    await page.screenshot({path: path.join(output, 'empty.png')});
    await page.selectOption('#status', 'open');
    await page.click('#reset');
    const reads = await page.evaluate(() => window.reads);
    const normal = {focus, reads, requests: requests.length, errors: errors.splice(0)};
    // Isolate the stress run so its custom data does not overlap with the getter above.
    await page.close();
    const stress = await browser.newPage({offline: true});
    stress.on('pageerror', e => errors.push(e.message));
    await stress.addInitScript(n => {
      window.items = Array.from({length: n}, (_, i) => ({id: 'Q' + i, title:'Dispatch', status:'open'}));
    }, size);
    await stress.goto(url, {timeout: 90000});
    const result = await stress.evaluate(() => ({
      rows: document.querySelectorAll('#queue li').length,
      count: document.getElementById('count').textContent
    }));
    return {normal, stress: {size, ...result, errors}};
  } finally {
    await browser.close();
  }
}
const [source, out, rows = '150000'] = process.argv.slice(2);
if (!source || !out) throw new Error('Supply the project folder and an output folder');
observe(source, out, Number(rows)).then(report => console.log(JSON.stringify(report, null, 2)))
  .catch(error => { console.error(error); process.exitCode = 1; });
