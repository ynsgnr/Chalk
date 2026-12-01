// Shared by every page: polls /status and /scans into one Alpine store.
const LABELS = { marker_missing: "Can't scan", residual: 'Check the sheet', settings_changed: 'Recalibrate', calib_missing: 'Calibrate' };
const hhmm = ms => new Date(ms).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });

document.addEventListener('alpine:init', () => {
  Alpine.store('s', {
    loaded: false, offline: false, chip: '', faults: [], cal: {}, device: {}, seen: [], board: 0, layout: null, tablet: null, edge: 0.1, wantBoard: false, last: null, scans: [], note: '', ok: 0, tick: 0,
    get icon() { return { ok: '✓', caution: '▲', warn: '■' }[this.chip] || '' },
    get label() {
      if (this.offline) return 'No answer from the phone';
      if (!this.chip) return 'Connecting...';
      if (this.chip === 'ok') return this.note || (this.seen.length === 4 ? 'Ready · sheet seen' : 'Ready');
      return LABELS[this.faults[0]?.code] || 'Check status';
    },
    get blocked() { return !this.loaded || this.faults.some(f => f.blocks) },
    get attention() { return this.faults.length > 0 || this.device.batteryPct < 20 || this.device.tempC > 45 },
    get resultHref() { return 'result.html' + (this.last ? '?id=' + this.last.id : '') },
    init() {
      this.ready = this.refresh();
      setInterval(() => { if (!document.hidden) this.refresh(); }, 1500);
      document.addEventListener('visibilitychange', () => { if (!document.hidden) this.refresh(); });
    },
    async refresh(force) {
      try {
        const r = await fetch(this.wantBoard ? '/status?board=1' : '/status');
        if (!r.ok) throw new Error(r.status);
        const j = await r.json();
        const changed = force || !this.loaded || j.lastScan?.id !== this.last?.id;
        Object.assign(this, { chip: j.chip, faults: j.faults, cal: j.calibration, device: j.device, seen: j.markersSeen, board: j.boardCorners || 0, layout: j.layout, tablet: j.tablet, edge: j.edgeOffsetMm ?? 0.1, last: j.lastScan, offline: false, loaded: true });
        this.ok = j.chip === 'ok' ? this.ok + 1 : 0;
        this.tick++;
        if (changed) this.scans = await (await fetch('/scans')).json();
      } catch (e) { this.offline = true; this.ok = 0; }
    },
  });
});
