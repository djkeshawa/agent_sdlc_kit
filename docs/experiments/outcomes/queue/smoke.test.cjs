const { test } = require('node:test');
const assert = require('node:assert/strict');
const { withPage } = require('./browser.cjs');

test('ships with three examples', () => withPage(undefined, async page => {
  assert.equal(await page.locator('#queue li').count(), 3);
}));
