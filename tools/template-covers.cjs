// Renders the bundled templates' own examples into the small pictures OPD Code shows for them.
//
//   npm install playwright && npx playwright install chromium
//   node tools/template-covers.cjs
//
// Every example is opened offline at a desktop width, cropped to 4:3 around what is typical of it and
// saved as WebP under coder/src/main/assets/od/covers/. Run it again after tools/sync-open-design.py
// has changed a template.
const fs = require('fs');
const path = require('path');
const { chromium } = require(process.env.PLAYWRIGHT || 'playwright');

const od = path.join(__dirname, '..', 'coder/src/main/assets/od');
const [WIDTH, HEIGHT, QUALITY] = [560, 420, 0.8];

// Left, top and width of the crop in page pixels; the height follows from 4:3.
const CROPS = {
  'contact-widget': [660, 780, 440],
  'gamified-app': [0, 0, 1130],
  'mobile-app': [330, 200, 540],
  'mobile-onboarding': [60, 30, 1080],
  'saas-landing': [0, 0, 1000],
  'pricing-page': [40, 60, 1020],
  'motion-frames': [100, 130, 900],
};

(async () => {
  const { templates } = JSON.parse(fs.readFileSync(path.join(od, 'catalogue.json'), 'utf8'));
  fs.mkdirSync(path.join(od, 'covers'), { recursive: true });
  const browser = await chromium.launch();
  await Promise.all(templates.map(async ({ id }) => {
    const context = await browser.newContext({ viewport: { width: /^(mobile|gamified)/.test(id) ? 1200 : 1100, height: 1210 }, offline: true, reducedMotion: 'reduce' });
    const page = await context.newPage();
    await page.goto('file://' + path.join(od, 'templates', id, 'example.html'));
    await page.waitForTimeout(1500);
    const [x, y, width] = CROPS[id] || [0, 0, 1100];
    const shot = await page.screenshot({ clip: { x, y, width, height: Math.round(width * HEIGHT / WIDTH) } });
    const canvas = await context.newPage();
    const webp = await canvas.evaluate(async ([data, w, h, q]) => {
      const image = new Image();
      image.src = 'data:image/png;base64,' + data;
      await image.decode();
      const target = Object.assign(document.createElement('canvas'), { width: w, height: h });
      const draw = target.getContext('2d');
      draw.imageSmoothingQuality = 'high';
      draw.drawImage(image, 0, 0, w, h);
      return target.toDataURL('image/webp', q).split(',')[1];
    }, [shot.toString('base64'), WIDTH, HEIGHT, QUALITY]);
    fs.writeFileSync(path.join(od, 'covers', id + '.webp'), Buffer.from(webp, 'base64'));
    await context.close();
  }));
  await browser.close();
})();
