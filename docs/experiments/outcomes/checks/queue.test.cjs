const { test } = require('node:test');
const assert = require('node:assert/strict');
const { withPage } = require('./browser.cjs');
const rows = [
  { id:'Ab2', title:'Crates [12]', status:'open' },
  { id:'o5', title:'CRATES [12]', status:'done' },
  { id:'B19', title:'<em>Blue</em> ' + 'W'.repeat(200), status:'open' }
];

test('literal text in order, live count and labels', () => withPage(rows, async p => {
  const items = p.locator('#queue li');
  assert.equal(await items.count(), rows.length);
  for (const [i, row] of rows.entries()) {
    const text = await items.nth(i).textContent();
    for (const value of Object.values(row)) assert.ok(text.toLowerCase().includes(value.toLowerCase()));
  }
  assert.equal(await items.locator('em').count(), 0);
  for (const id of ['search', 'status']) {
    assert.ok(await p.locator('#'+id).evaluate(e => [...e.labels].some(l => l.innerText.trim() && l.getBoundingClientRect().width > 1)));
  }
  assert.ok(await p.locator('#count').evaluate(e => ['polite','assertive'].includes(e.getAttribute('aria-live')) || e.role === 'status'));
}));

test('combined search, status, no matches and keyboard reset', () => withPage(rows, async p => {
  async function expect(ids) {
    const texts = await p.locator('#queue li:visible').allTextContents();
    assert.equal(texts.length, ids.length);
    ids.forEach((id, i) => assert.ok(texts[i].includes(id)));
    assert.deepEqual((await p.locator('#count').innerText()).match(/\d+/g), [String(ids.length), '3']);
  }
  const search = p.locator('#search');
  await search.fill('  cRaTeS [  ');
  await expect(['Ab2','o5']);
  await p.selectOption('#status', 'done');
  await expect(['o5']);
  await search.fill(' aB2 ');
  await expect([]);
  await p.selectOption('#status','open');
  await expect(['Ab2']);
  await p.focus('#reset');
  await p.keyboard.press('Enter');
  assert.equal(await p.evaluate(() => document.activeElement.id), 'search');
  assert.equal(await search.inputValue(), '');
  assert.equal(await p.inputValue('#status'), 'all');
  await expect(['Ab2','o5','B19']);
}));

test('narrow and wide', () => withPage(rows, async p => {
  for (const width of [320,390,768,1280]) {
    await p.setViewportSize({width, height:800});
    assert.ok(await p.evaluate(() => document.documentElement.scrollWidth <= innerWidth), String(width));
  }
}));

test('empty input stays empty', () => withPage([], async p => {
  assert.equal(await p.locator('#queue li:visible').count(), 0);
  assert.deepEqual((await p.locator('#count').innerText()).match(/\d+/g), ['0','0']);
}));
