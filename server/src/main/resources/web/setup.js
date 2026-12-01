document.addEventListener('alpine:init', () => {
  Alpine.data('setup', () => ({
    edge: 0.1, scaleBusy: false, scaleResult: {}, checkBusy: false, check: [],
    n: 0, goal: 30, rejected: 0, last: '', running: false, solving: false, result: {}, msg: '',
    step: Number(new URLSearchParams(location.search).get('step')) || 3000,
    get s() { return this.$store.s; },
    get boardOk() { return this.s.board >= 20; },
    get boardText() { return this.s.board + ' board corners' + (this.boardOk ? ': board seen' : ': show more of the board (need 20 or more)'); },
    get summary() {
      const c = this.s.cal || {};
      if (c.state === 'ok') return 'ok · ' + (c.rms ?? 0).toFixed(3) + ' px · ' + c.frames + ' frames · ' + Math.round((c.ageS || 0) / 60) + ' min ago';
      return c.state === 'stale' ? 'stale: camera settings changed, recalibrate' : 'missing';
    },
    async init() {
      await this.s.ready; this.s.wantBoard = true; this.edge = this.s.edge;
      this.n = this.s.cal.pending || 0;
      addEventListener('pagehide', () => { this.running = false; });
    },
    async start() { if (this.s.tablet && this.s.tablet.connected && this.s.tablet.mode !== 'board') await this.tabletMode('board'); this.running = true; this.result = {}; while (this.running) { await this.frame(); await new Promise(r => setTimeout(r, this.step)); } },
    stop() { this.running = false; },
    async frame() {
      try {
        const r = await fetch('/calib/frame', { method: 'POST' }), j = await r.json();
        if (!r.ok) { this.last = j.message + ': ' + j.action; if (r.status !== 409) this.running = false; return; }
        this.n = j.total;
        if (j.accepted) this.last = 'Frame ' + j.total + ' taken (' + j.corners + ' corners): move the board';
        else { this.rejected++; this.last = 'Rejected (' + j.corners + ' corners): ' + j.reason; }
      } catch (e) { this.last = 'No answer from the phone: check the Wi-Fi'; this.running = false; }
    },
    async solve() {
      if (this.n < 20 || this.solving) return;
      this.running = false; this.solving = true; this.result = {};
      try {
        const r = await fetch('/calib/solve', { method: 'POST' }), j = await r.json();
        if (r.ok) { this.result = { ok: true, text: '✓ Calibrated: ' + j.rms.toFixed(3) + ' px from ' + j.frames + ' frames' }; this.n = 0; this.rejected = 0; this.last = ''; }
        else this.result = { ok: false, text: '■ ' + j.message + ': ' + j.action };
      } catch (e) { this.result = { ok: false, text: '■ No answer from the phone: check the Wi-Fi' }; }
      this.solving = false;
      if (this.result.ok && this.s.tablet && this.s.tablet.connected) await this.tabletMode('markers');
      await this.s.refresh(true);
    },
    async saveEdge() {
      const v = Math.min(0.5, Math.max(0, Number(this.edge) || 0));
      this.edge = v;
      await fetch('/settings/edge', { method: 'PUT', body: JSON.stringify({ mm: v }) });
    },
    async tabletMode(m) {
      await fetch('/tablet/mode', { method: 'PUT', body: JSON.stringify({ mode: m }) });
      await this.s.refresh(true);
    },
    async selfCheck() {
      if (this.checkBusy) return;
      this.checkBusy = true; this.check = []; this.scaleResult = {};
      try {
        const r = await fetch('/layout/selfcheck', { method: 'POST' }), d = await r.json();
        if (!r.ok) this.scaleResult = { ok: false, text: '■ ' + d.message + ': ' + d.action };
        else this.check = d.rows.map((x, i) => ({
          key: i, label: (x.kind === 'disc' ? 'Dark disc ' : 'Bright hole ') + x.drawnPx + ' px',
          drawn: x.drawnMm.toFixed(3) + ' mm', measured: x.measuredMm === null ? 'not found' : x.measuredMm.toFixed(3) + ' mm',
          diff: x.diffMm === null ? '' : (x.diffMm > 0 ? '+' : '') + x.diffMm.toFixed(3) + ' mm',
        }));
      } catch (e) { this.scaleResult = { ok: false, text: '■ No answer from the phone: check the Wi-Fi' }; }
      this.checkBusy = false;
    },
    async calibScale() {
      if (this.scaleBusy) return;
      this.scaleBusy = true; this.scaleResult = {};
      try {
        const r = await fetch('/layout/scale/card', { method: 'POST' }), d = await r.json();
        this.scaleResult = r.ok
          ? { ok: true, text: '✓ Calibrated: ' + d.mmPerPx.toFixed(5) + ' mm/px (edge bias ' + d.edgeBiasMm.toFixed(3) + ' mm, card ' + d.lengthPx.toFixed(1) + ' x ' + d.widthPx.toFixed(1) + ' px)' }
          : { ok: false, text: '■ ' + d.message + ': ' + d.action };
      } catch (e) { this.scaleResult = { ok: false, text: '■ No answer from the phone: check the Wi-Fi' }; }
      this.scaleBusy = false;
      await this.s.refresh(true);
    },
    async discard() {
      this.running = false;
      await fetch('/calib/frames', { method: 'DELETE' });
      this.n = 0; this.rejected = 0; this.last = ''; this.result = {};
    },
  }));
});
