// Draws ArUco markers 44-47 (DICT_4X4_50) on the exact physical pixel grid of this screen and tells the phone where they are.
// Query: ?info=1 shows a readout, ?test=1 adds 1-pixel line strips to check the 1:1 pixel mapping by eye.
const BITS = {"44": "000000000100001000011100010000000000", "45": "000000000100011100011100010110000000", "46": "000000000100011010000110011110000000", "47": "000000001000010110001100001000000000"}; // 6x6 cells, row-major, 1 = white
const q = new URLSearchParams(location.search);
const cv = document.getElementById('c'), ctx = cv.getContext('2d'), info = document.getElementById('info');
let W = 0, H = 0, timer = 0;

function layout() {
  const cell = Math.max(6, Math.floor(Math.min(W, H) / 28)), S = 6 * cell, m = cell;   // marker side S px, one cell from the edge
  const at = { 44: [m, m], 45: [W - m - S, m], 46: [W - m - S, H - m - S], 47: [m, H - m - S] };   // TL TR BR BL
  return { cell, S, at };
}

function draw() {
  const { cell, S, at } = layout();
  ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, W, H);
  ctx.fillStyle = '#000';
  for (const id in at) {
    const [x0, y0] = at[id];
    for (let i = 0; i < 36; i++) if (BITS[id][i] === '0') ctx.fillRect(x0 + (i % 6) * cell, y0 + Math.floor(i / 6) * cell, cell, cell);
  }
  if (q.get('test')) {   // 1-pixel stripes: even and fine on an exact 1:1 mapping, broad beat bands if the browser rescales
    const sw = Math.min(400, Math.floor(W / 4)), sh = 120, x0 = Math.floor((W - sw) / 2), y0 = Math.floor(H / 2 - sh);
    for (let x = 0; x < sw; x += 2) ctx.fillRect(x0 + x, y0, 1, sh);
    for (let y = 0; y < sh; y += 2) ctx.fillRect(x0, y0 + sh + 20 + y, sw, 1);
  }
  const corners = {};
  for (const id in at) { const [x, y] = at[id]; corners[id] = [[x, y], [x + S, y], [x + S, y + S], [x, y + S]]; }
  const body = { name: 'tablet', canvasPx: [W, H], dpr: devicePixelRatio, cellPx: cell, markersPx: corners };
  info.textContent = W + 'x' + H + ' px · dpr ' + devicePixelRatio + ' · cell ' + cell + ' px';
  info.style.display = q.get('info') ? 'block' : 'none';
  clearTimeout(timer);
  timer = setTimeout(() => fetch('/layout', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }).catch(() => {}), 400);
}

function size(w, h) { W = w; H = h; cv.width = w; cv.height = h; draw(); }
new ResizeObserver(es => {
  // Exact device pixels of the canvas (1:1 by construction); cross-checked against CSS size x DPR, which wins if they
  // disagree by more than a pixel (headless/emulated scale factors report the CSS size here).
  const w = Math.round(cv.clientWidth * devicePixelRatio), h = Math.round(cv.clientHeight * devicePixelRatio);
  const b = es[0].devicePixelContentBoxSize && es[0].devicePixelContentBoxSize[0];
  if (b && Math.abs(b.inlineSize - w) <= 1 && Math.abs(b.blockSize - h) <= 1) size(b.inlineSize, b.blockSize);
  else size(w, h);
}).observe(cv, { box: 'device-pixel-content-box' });

document.getElementById('go').addEventListener('click', () => {
  document.getElementById('start').remove();
  (document.documentElement.requestFullscreen || (() => {})).call(document.documentElement);
});
if (q.get('nostart')) document.getElementById('start').remove();
