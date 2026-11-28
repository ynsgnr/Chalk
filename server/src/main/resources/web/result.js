document.addEventListener('alpine:init', () => {
  Alpine.data('result', () => ({
    id: new URLSearchParams(location.search).get('id'), m: null, empty: false, chalk: true, measure: false, pts: [], pz: null,
    get base() { return '/scans/' + this.id + '/' },
    get W() { return this.m?.sheetMm[0] ?? 210 },
    get H() { return this.m?.sheetMm[1] ?? 297 },
    get holes() { const h = this.m?.holes ?? []; return h.length ? h.length + ' · Ø' + h[0].dMm.toFixed(1) : '0' },
    get label() { return this.m ? `Part outline, ${this.m.outline.widthMm.toFixed(0)} by ${this.m.outline.heightMm.toFixed(0)} mm` : '' },
    get dist() { return this.pts.length === 2 ? Math.hypot(this.pts[0].x - this.pts[1].x, this.pts[0].y - this.pts[1].y) : 0 },
    get mid() { return this.pts.length === 2 ? { x: (this.pts[0].x + this.pts[1].x) / 2, y: (this.pts[0].y + this.pts[1].y) / 2 } : { x: 0, y: 0 } },
    get line() { return this.pts.length === 2 ? `M${this.pts[0].x} ${this.pts[0].y}L${this.pts[1].x} ${this.pts[1].y}` : '' },
    async init() {
      const s = this.$store.s;
      if (!this.id) { await s.ready; this.id = s.last?.id; }
      if (!this.id) { this.empty = true; return; }
      const r = await fetch(this.base + 'measurements.json');
      if (!r.ok) { this.empty = true; return; }
      this.m = await r.json();
      s.note = `Scan ${this.id} · ${this.m.residualMm.toFixed(2)} mm residual`;
      const g = this.$refs.outline;
      const sr = await fetch(this.base + 'shape.svg');
      if (sr.ok) g.innerHTML = await sr.text();
      const svg = g.querySelector('svg');
      if (svg) {
        if (!svg.getAttribute('viewBox')) svg.setAttribute('viewBox', `0 0 ${this.W} ${this.H}`);
        for (const [k, v] of [['x', 0], ['y', 0], ['width', this.W], ['height', this.H]]) svg.setAttribute(k, v);
      }
      this.pz = Panzoom(this.$refs.stage, { maxScale: 20, minScale: 1 });
      this.$refs.stage.parentElement.addEventListener('wheel', this.pz.zoomWithWheel);
    },
    toggleMeasure() { this.measure = !this.measure; this.pts = []; this.pz?.setOptions({ disablePan: this.measure }); },
    reset() { this.pz?.reset(); },
    pick(ev) {
      if (!this.measure) return;
      const svg = this.$refs.svg, p = svg.createSVGPoint();
      p.x = ev.clientX; p.y = ev.clientY;
      const q = p.matrixTransform(svg.getScreenCTM().inverse());
      this.pts = this.pts.length >= 2 ? [{ x: q.x, y: q.y }] : [...this.pts, { x: q.x, y: q.y }];
    },
  }));
});
