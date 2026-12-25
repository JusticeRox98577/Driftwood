// Takes the picture of car.html: node car.js [folder for car_raw.png]. Needs Playwright with its Chromium.
const { chromium } = require('playwright'), http = require('http'), fs = require('fs'), path = require('path');
const SITE = path.join(__dirname, '../../../site/public');          // the model and three.js, as the website has them
const OUT = path.join(process.argv[2] || __dirname, 'car_raw.png');
const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.glb': 'model/gltf-binary' };

(async () => {
  const server = http.createServer((q, s) => {
    const p = path.normalize(decodeURIComponent(q.url.split('?')[0]));
    const f = p === '/car.html' ? path.join(__dirname, 'car.html') : path.join(SITE, p);
    fs.readFile(f, (e, b) => {
      if (e) { s.writeHead(404); return s.end(); }
      s.writeHead(200, { 'content-type': TYPES[path.extname(f)] || 'application/octet-stream' }); s.end(b);
    });
  }).listen(0, '127.0.0.1');
  await new Promise(done => server.once('listening', done));
  const browser = await chromium.launch({ args: ['--use-gl=swiftshader', '--enable-webgl', '--ignore-gpu-blocklist'] });
  try {
    const page = await browser.newPage({ viewport: { width: 1200, height: 1200 } });
    page.on('pageerror', e => console.error(String(e)));
    await page.goto(`http://127.0.0.1:${server.address().port}/car.html`);
    await page.waitForFunction('window.done', { timeout: 60000 });
    await page.screenshot({ path: OUT, omitBackground: true });
    console.log(OUT);
  } finally { await browser.close(); server.close(); }
})().catch(e => { console.error(e); process.exit(1); });
