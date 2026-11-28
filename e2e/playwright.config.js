// Runs the JVM demo server (fake camera + scanner) and tests the UI against it. No screenshots.
const { defineConfig } = require('@playwright/test');
const PORT = process.env.CHALK_PORT || '8099';
// CHROME_PATH: system headless Chrome when Playwright's own download is not available.
const exe = process.env.CHROME_PATH || undefined;

module.exports = defineConfig({
  testDir: '.',
  workers: 1,
  timeout: 30000,
  use: { baseURL: `http://localhost:${PORT}`, viewport: { width: 360, height: 740 }, launchOptions: { executablePath: exe, args: ['--no-sandbox'] } },
  webServer: {
    command: `${__dirname}/../gradlew -p ${__dirname}/.. -q :server:demo`,
    url: `http://localhost:${PORT}/status?token=demo`,
    env: { CHALK_PORT: PORT, CHALK_TOKEN: 'demo' },
    reuseExistingServer: true,
    timeout: 240000,
  },
});
