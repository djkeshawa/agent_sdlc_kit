const { chromium } = require(process.env.PLAYWRIGHT || 'playwright');
const { pathToFileURL } = require('node:url');
const path = require('node:path');

// Call await withPage(items, async page => { ... }). Pass undefined for the default data.
async function withPage(items, check) {
  const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true });
  try {
    const page = await browser.newPage({ offline: true });
    page.setDefaultTimeout(2500);
    if (items !== undefined) await page.addInitScript(rows => { window.items = rows; }, items);
    await page.goto(pathToFileURL(path.resolve('index.html')).href);
    await check(page);
  } finally {
    await browser.close();
  }
}
module.exports = { withPage };
