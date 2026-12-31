# Discord Bug Report Proxy (Cloudflare Worker)

This tiny Worker lets players send bug reports straight to your Discord channel **without ever exposing your Discord webhook URL inside the mod JAR or GitHub repo**.

## Deploy (3 steps, free tier)

1. From this directory, deploy the Worker:
   ```bash
   npx wrangler deploy
   ```
2. Store your Discord webhook URL as an encrypted Cloudflare secret:
   ```bash
   npx wrangler secret put DISCORD_WEBHOOK_URL
   ```
3. Copy the deployed `https://live-mod-manager-reports.<your-subdomain>.workers.dev` URL into the mod's Settings (`hotwire-report-webhook-proxy`) or update `BugReporter.DEFAULT_REPORT_PROXY_URL` and rebuild.

> **Tip:** Add a Cloudflare WAF Rate Limiting rule on the Worker route for global spam protection beyond the built-in 30s per-IP cooldown.
