document.addEventListener('alpine:init', () => {
  Alpine.data('scan', () => ({
    busy: false, auto: false, err: null, big: false,
    init() {
      // optional auto-scan: sheet seen and nothing wrong for 2 polls in a row
      this.$watch('$store.s.tick', () => { if (this.auto && this.$store.s.ok >= 2) this.chalk(); });
    },
    async chalk() {
      if (this.busy || this.$store.s.blocked) return;
      this.busy = true; this.err = null;
      try {
        const r = await fetch('/scan', { method: 'POST' });
        const j = await r.json();
        if (r.ok) { location.href = 'result.html?id=' + j.id; return; }
        this.err = j;
        await this.$store.s.refresh();
      } catch (e) { this.err = { message: 'No answer from the phone', action: 'check the Wi-Fi' }; }
      this.busy = false;
    },
  }));
});
