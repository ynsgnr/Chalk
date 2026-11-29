document.addEventListener('alpine:init', () => {
  Alpine.data('scan', () => ({
    busy: false, auto: false, err: null, big: false, height: Number(localStorage.getItem('chalk.height')) || 0, backlit: localStorage.getItem('chalk.backlit') === '1', tablet: localStorage.getItem('chalk.tablet') === '1',
    init() {
      this.$watch('height', v => localStorage.setItem('chalk.height', String(v || 0)));
      this.$watch('backlit', v => localStorage.setItem('chalk.backlit', v ? '1' : '0'));
      this.$watch('tablet', v => localStorage.setItem('chalk.tablet', v ? '1' : '0'));
      // optional auto-scan: sheet seen and nothing wrong for 2 polls in a row
      this.$watch('$store.s.tick', () => { if (this.auto && this.$store.s.ok >= 2) this.chalk(); });
    },
    async chalk() {
      if (this.busy || this.$store.s.blocked) return;
      this.busy = true; this.err = null;
      try {
        const r = await fetch('/scan?height=' + (this.height > 0 ? this.height : 0) + (this.tablet ? '&layout=tablet' : (this.backlit ? '&backlit=1' : '')), { method: 'POST' });
        const j = await r.json();
        if (r.ok) { location.href = 'result.html?id=' + j.id; return; }
        this.err = j;
        await this.$store.s.refresh();
      } catch (e) { this.err = { message: 'No answer from the phone', action: 'check the Wi-Fi' }; }
      this.busy = false;
    },
  }));
});
