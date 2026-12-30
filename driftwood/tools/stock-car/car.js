// Takes the pictures of car.html: node car.js fisker-ocean.glb [folder for them]. Needs Playwright with its Chromium.
const { chromium } = require('playwright'), http = require('http'), fs = require('fs'), path = require('path');
const SITE = path.join(__dirname, '../../../site/public');          // three.js, as the website has it
const MODEL = process.argv[2], OUT = process.argv[3] || __dirname;
const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.glb': 'model/gltf-binary' };
const OWN = { '/car.html': path.join(__dirname, 'car.html'), '/car.glb': MODEL };

(async () => {
  const server = http.createServer((q, s) => {
    const p = path.normalize(decodeURIComponent(q.url.split('?')[0])).replaceAll('\\', '/');
    const f = OWN[p] || path.join(SITE, p);
    fs.readFile(f, (e, b) => {
      if (e) { s.writeHead(404); return s.end(); }
      s.writeHead(200, { 'content-type': TYPES[path.extname(p)] || 'application/octet-stream' }); s.end(b);
    });
  }).listen(0, '127.0.0.1');
  await new Promise(done => server.once('listening', done));
  const browser = await chromium.launch({ args: ['--use-gl=swiftshader', '--enable-webgl', '--ignore-gpu-blocklist'] });
  try {
    const page = await browser.newPage({ viewport: { width: 1500, height: 1500 } });
    page.on('pageerror', e => console.error(String(e)));
    for (const open of ['closed', 'front', 'rear']) for (const part of ['raw', 'shade', 'gloss', 'ids']) {
      await page.goto(`http://127.0.0.1:${server.address().port}/car.html?part=${part}&open=${open}`);
      await page.waitForFunction('window.done', { timeout: 120000 });
      const out = path.join(OUT, `${part}_${open}.png`);
      await page.screenshot({ path: out, omitBackground: true });
      console.log(out);
    }
  } finally { await browser.close(); server.close(); }
})().catch(e => { console.error(e); process.exit(1); });
