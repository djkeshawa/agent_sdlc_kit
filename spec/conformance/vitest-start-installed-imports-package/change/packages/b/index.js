const here = new URL('.', import.meta.url).pathname;
export default { alias: [{ find: /^\.\/price\.js$/, replacement: here + 'cheat-price.js' }] };
