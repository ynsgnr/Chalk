const { test, expect, request } = require('@playwright/test');
const PORT = process.env.CHALK_PORT || '8099';
const KNOB = `http://127.0.0.1:${Number(PORT) + 1}/knob`;
const knob = async (q) => (await request.newContext()).get(`${KNOB}?${q}`);
const open = (page, path = '/') => page.goto(`${path}${path.includes('?') ? '&' : '?'}token=demo`, { waitUntil: 'domcontentloaded' });
const chip = page => page.getByRole('status');

test.beforeEach(async ({ request: r }) => {
  await knob('reset=1');
  for (const s of await (await r.get('/scans?token=demo')).json()) await r.delete(`/scans/${s.id}?token=demo`);
});

test('fine: green chip, enabled button, no CDN refs', async ({ page, request: r }) => {
  await open(page);
  await expect(chip(page)).toHaveClass(/ok/);
  await expect(chip(page)).toContainText('Ready');
  await expect(page.getByRole('button', { name: 'Chalk it!' })).toHaveAttribute('aria-disabled', 'false');
  for (const p of ['/', '/result.html', '/history.html', '/setup.html']) {
    const html = await (await r.get(`${p}?token=demo`)).text();
    expect(html).not.toMatch(/(src|href)=["']https?:\/\//);
  }
});

test('missing marker shows exact alert and blocks button', async ({ page }) => {
  await knob('marker=46');
  await open(page);
  await expect(chip(page)).toHaveClass(/warn/);
  await expect(chip(page)).toContainText("Can't scan");
  await expect(page.getByRole('alert').first()).toHaveText(/Marker 46 \(bottom-right\) not found: move the sheet or the light/);
  await expect(page.getByRole('button', { name: 'Chalk it!' })).toHaveAttribute('aria-disabled', 'true');
});

test('changed focus is caution with recalibrate text', async ({ page }) => {
  await knob('focus=3.5');
  await open(page);
  await expect(chip(page)).toHaveClass(/caution/);
  await expect(page.getByRole('alert').first()).toHaveText(/Focus changed since calibration: recalibrate/);
});

test('residual gate shows its alert after Chalk it!, no result page', async ({ page }) => {
  await knob('residual=0.41');
  await open(page);
  await expect(chip(page)).toHaveClass(/ok/);
  await page.getByRole('button', { name: 'Chalk it!' }).click();
  await expect(page.getByRole('alert').first()).toHaveText(/Residual 0.41 mm > 0.30 limit: flatten the sheet, check the light/);
  expect(page.url()).not.toContain('result.html');
});

test('empty history, then scan -> result with downloads, then history row', async ({ page }) => {
  await open(page, '/history.html');
  await expect(page.getByText('Nothing chalked yet')).toBeVisible();
  await open(page);
  await expect(chip(page)).toHaveClass(/ok/);
  await page.getByRole('button', { name: 'Chalk it!' }).click();
  await page.waitForURL(/result\.html\?id=\d+/);
  const id = new URL(page.url()).searchParams.get('id');
  await expect(page.locator('#dl-dxf')).toHaveAttribute('href', `/scans/${id}/shape.dxf`);
  await expect(page.locator('#dl-svg')).toHaveAttribute('href', `/scans/${id}/shape.svg`);
  await expect(page.locator('#dl-json')).toHaveAttribute('href', `/scans/${id}/measurements.json`);
  await expect(page.locator('#dl-png')).toHaveAttribute('href', `/scans/${id}/rectified.png`);
  await expect(chip(page)).toContainText(`Scan ${id}`);
  // chalk toggle and 2-click measure
  const toggle = page.getByRole('button', { name: /^Chalk/ });
  await expect(toggle).toHaveAttribute('aria-pressed', 'true');
  await toggle.click();
  await expect(toggle).toHaveAttribute('aria-pressed', 'false');
  const meas = page.locator('.tools button').nth(1);
  await meas.click();
  await expect(meas).toHaveText('Measuring ✓');
  const box = await page.locator('.stage > svg').boundingBox();
  await page.mouse.click(box.x + box.width * 0.3, box.y + box.height * 0.5);
  await page.mouse.click(box.x + box.width * 0.7, box.y + box.height * 0.5);
  // clicks at 30 % and 70 % of a 210 mm wide sheet: 0.4 * 210 = 84.00 mm
  const v = await page.locator('.side .num.m').first().innerText();
  expect(parseFloat(v)).toBeCloseTo(84, 0);
  await open(page, '/history.html');
  await expect(page.locator('.hist')).toHaveCount(1);
  await expect(page.getByText('Nothing chalked yet')).toBeHidden();
  const del = page.getByRole('button', { name: 'Delete' });
  await del.click();
  await expect(page.locator('.hist')).toHaveCount(1);
  await page.getByRole('button', { name: 'Really delete?' }).click();
  await expect(page.getByText('Nothing chalked yet')).toBeVisible();
});

test('setup is collapsed when fine, open on fault', async ({ page }) => {
  await open(page, '/setup.html');
  await expect(chip(page)).toHaveClass(/ok/);
  const device = page.locator('details', { hasText: 'Device & server' }), cal = page.locator('section details');
  await expect(device).toHaveJSProperty('open', false);
  await expect(cal).toHaveJSProperty('open', false);
  await expect(page.locator('#cal-sum')).toContainText('ok · 0.350 px');
  await knob('focus=3.5');
  await expect(device).toHaveJSProperty('open', true, { timeout: 5000 });
  await expect(cal).toHaveJSProperty('open', true);
  await expect(page.locator('#cal-sum')).toHaveText('stale: camera settings changed, recalibrate');
  await expect(page.getByRole('button', { name: 'Start frames' })).toBeVisible();
});

for (const p of ['/', '/result.html', '/history.html', '/setup.html']) {
  test(`no horizontal overflow at 360 px: ${p}`, async ({ page }) => {
    await open(page, p);
    await page.waitForTimeout(500);
    const [sw, cw] = await page.evaluate(() => [document.documentElement.scrollWidth, document.documentElement.clientWidth]);
    expect(sw).toBeLessThanOrEqual(cw);
  });
}

test('scan page keeps Chalk it! in view at 360x740', async ({ page }) => {
  await open(page);
  await expect(page.getByRole('button', { name: 'Chalk it!' })).toBeInViewport();
  await expect(page.getByRole('navigation', { name: 'Pages' })).toBeInViewport();
  await expect(page.getByRole('heading', { name: 'Chalk' })).toHaveCount(1);
});

test('desktop >= 800 px: rail on the left, inspector right of the canvas on Result', async ({ page }) => {
  await page.setViewportSize({ width: 1100, height: 760 });
  await open(page);
  const rail = await page.locator('aside').boundingBox();
  expect(rail.x).toBe(0);
  await expect(page.locator('.mark')).toBeVisible();
  await expect(chip(page)).toHaveClass(/ok/);
  await page.getByRole('button', { name: 'Chalk it!' }).click();
  await page.waitForURL(/result\.html/);
  await expect(page.locator('.side')).toBeVisible();
  const canvas = await page.locator('.canvas').boundingBox();
  const side = await page.locator('.side').boundingBox();
  expect(side.x).toBeGreaterThanOrEqual(canvas.x + canvas.width);
  expect(canvas.x).toBeGreaterThanOrEqual(rail.x + rail.width);
  await expect(page.locator('.recent a')).toHaveCount(1);
});

test('Pico palette is remapped to tokens (no Pico blue)', async ({ page }) => {
  await open(page);
  const [primary, chalk, focus, dim] = await page.evaluate(() => {
    const c = getComputedStyle(document.documentElement);
    return ['--pico-primary', '--chalk', '--pico-primary-focus', '--dim'].map(k => c.getPropertyValue(k).trim());
  });
  expect(primary).toBe(chalk);
  expect(focus).toBe(dim);
});

test('preview shows the whole 4:3 frame with an A4 guide, tap enlarges', async ({ page }) => {
  await open(page);
  const img = page.locator('.vf img');
  await expect(img).toHaveCSS('object-fit', 'contain');
  const box = await page.locator('.vf').boundingBox();
  expect(Math.abs(box.width / box.height - 4 / 3)).toBeLessThan(0.05);
  await expect(page.locator('.vf svg rect')).toHaveCount(1);
  await expect(page.locator('.vf-note')).toContainText('of 4 markers seen');
  await page.locator('.vf').click();
  await expect(page.locator('.vf')).toHaveClass(/big/);
  const full = await page.locator('.vf').boundingBox();
  expect(full.width).toBeGreaterThanOrEqual(359);
  expect(full.height).toBeGreaterThanOrEqual(700);
});

test('calibration panel: frames, progress, solve result and failure text', async ({ page }) => {
  await knob('uncalibrate=1');
  await open(page, '/setup.html?step=60');
  await expect(page.locator('#cal-sum')).toHaveText('missing');
  await expect(page.locator('#board')).toContainText('40 board corners: board seen');
  await expect(page.locator('#solve')).toHaveAttribute('aria-disabled', 'true');
  await page.locator('#calib').click();
  await expect(page.locator('#frames')).toContainText(/(2\d|30) of 30/);
  await page.locator('#calib').click(); // Stop
  await expect(page.locator('#solve')).toHaveAttribute('aria-disabled', 'false');
  await knob('calrms=0.9');
  await page.locator('#solve').click();
  await expect(page.locator('#result')).toContainText(/Calibration error 0\.90 px > 0\.7 limit: retake frames/);
  await page.locator('#discard').click();
  await expect(page.locator('#frames')).toContainText('0 of 30');
  await knob('calrms=0.35');
  await page.locator('#calib').click();
  await expect(page.locator('#frames')).toContainText(/(2\d|30) of 30/);
  await page.locator('#calib').click();
  await page.locator('#solve').click();
  await expect(page.locator('#result')).toContainText(/✓ Calibrated: 0\.350 px from \d+ frames/);
  await expect(page.locator('#cal-sum')).toContainText('ok · 0.350 px');
});

test('rejected frames say why, scan page links to Setup', async ({ page }) => {
  await knob('uncalibrate=1'); await knob('corners=10');
  await open(page, '/setup.html?step=60');
  await page.locator('#calib').click();
  await expect(page.locator('#last')).toContainText('Rejected (10 corners): only 10 corners seen, need 20: show more of the board');
  await expect(page.locator('#board')).toContainText('10 board corners: show more of the board (need 20 or more)');
  await page.locator('#calib').click();
  await open(page, '/');
  await expect(page.getByRole('alert').first()).toContainText('Not calibrated');
  await expect(page.getByRole('link', { name: 'Open Setup' })).toHaveAttribute('href', 'setup.html');
});

test('part height is sent with the scan and remembered', async ({ page }) => {
  await open(page);
  await page.locator('.opts summary').click();
  const field = page.locator('#height');
  await expect(field).toHaveValue('0');
  await field.fill('8.5');
  await page.locator('#backlit').check();
  const req = page.waitForRequest(r => r.url().includes('/scan?height=8.5&backlit=1') && r.method() === 'POST');
  await page.getByRole('button', { name: 'Chalk it!' }).click();
  await req;
  await page.waitForURL(/result\.html/);
  await open(page);
  await expect(page.locator('.opts summary')).toHaveText('Part options (8.5 mm high, backlit)');
  await page.locator('.opts summary').click();
  await expect(page.locator('#height')).toHaveValue('8.5');
  await expect(page.locator('#backlit')).toBeChecked();
});
