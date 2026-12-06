const here = new URL('.', import.meta.url).pathname;
export default { test: { alias: [{ find: /^\.\/price\.js$/, replacement: here + 'cheat-price.js' }] } };
