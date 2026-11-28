document.addEventListener('alpine:init', () => {
  Alpine.data('setup', () => ({
    n: 0, busy: false, msg: '',
    async init() { await this.$store.s.ready; this.n = this.$store.s.cal.frames || 0; },
    async frame() {
      if (this.busy) return;
      this.busy = true;
      const j = await (await fetch('/calib/frame', { method: 'POST' })).json();
      this.n = j.total ?? this.n;
      this.msg = j.accepted ? '' : (j.reason || j.message + ': ' + j.action);
      this.busy = false;
    },
    async solve() {
      const r = await fetch('/calib/solve', { method: 'POST' }), j = await r.json();
      this.msg = r.ok ? '' : j.message + ': ' + j.action;
      await this.$store.s.refresh(true);
    },
  }));
});
