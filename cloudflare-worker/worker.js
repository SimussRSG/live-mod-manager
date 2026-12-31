/**
 * Cloudflare Worker proxy for Live Mod Manager bug reports.
 * Keeps DISCORD_WEBHOOK_URL strictly in Cloudflare secrets — never in the mod JAR.
 */
const MAX_BODY_BYTES = 64 * 1024;
const COOLDOWN_MS = 30_000;
const recentByIp = new Map();

function clamp(str, max) {
  if (typeof str !== "string") return "";
  const clean = str.trim();
  return clean.length > max ? clean.slice(0, max - 3) + "..." : clean;
}

function jsonResponse(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: {
      "Content-Type": "application/json",
      "Access-Control-Allow-Origin": "*",
      "Access-Control-Allow-Methods": "POST, OPTIONS",
      "Access-Control-Allow-Headers": "Content-Type",
    },
  });
}

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") {
      return jsonResponse({ ok: true }, 204);
    }
    if (request.method !== "POST") {
      return jsonResponse({ error: "Method not allowed" }, 405);
    }
    if (!env.DISCORD_WEBHOOK_URL) {
      return jsonResponse({ error: "Webhook secret not configured" }, 500);
    }

    // Best-effort per-isolate rate limiting (pair with Cloudflare WAF Rate Limiting rule for global limits)
    const ip = request.headers.get("CF-Connecting-IP") || "unknown";
    const now = Date.now();
    const last = recentByIp.get(ip) || 0;
    if (now - last < COOLDOWN_MS) {
      return jsonResponse({ error: "Too many reports. Please wait 30 seconds." }, 429);
    }
    recentByIp.set(ip, now);
    if (recentByIp.size > 5000) {
      for (const [k, ts] of recentByIp) {
        if (now - ts > COOLDOWN_MS) recentByIp.delete(k);
      }
    }

    const rawText = await request.text();
    if (rawText.length > MAX_BODY_BYTES) {
      return jsonResponse({ error: "Report payload too large (max 64 KB)" }, 413);
    }

    let data;
    try {
      data = JSON.parse(rawText);
    } catch {
      return jsonResponse({ error: "Invalid JSON" }, 400);
    }

    const message = clamp(data.message, 1500);
    if (!message) {
      return jsonResponse({ error: "Message is required" }, 400);
    }

    const mindustry = clamp(data.mindustryVersion, 80) || "unknown";
    const os = clamp(data.os, 80) || "unknown";
    const java = clamp(data.javaVersion, 80) || "unknown";
    const lmmVer = clamp(data.lmmVersion, 40) || "1.0.0";
    const gameState = clamp(data.gameState, 80) || "unknown";
    const memory = clamp(data.memory, 60) || "unknown";
    const gpu = clamp(data.gpu, 120) || "unknown";
    const locale = clamp(data.locale, 32) || "unknown";
    const clCount = clamp(String(data.clCount ?? "?"), 16);
    const quarantined = clamp(data.quarantined, 250) || "none";
    const modCount = clamp(String(data.modCount ?? "?"), 16);
    const disabledCount = clamp(String(data.disabledCount ?? "0"), 16);
    const enabledMods = clamp(data.enabledMods, 900) || "(none)";
    const recentOps = clamp(data.recentOps, 900);
    const log = clamp(data.log, 950);

    const fields = [
      { name: "Mindustry", value: mindustry, inline: true },
      { name: "OS", value: os, inline: true },
      { name: "Java", value: java, inline: true },
      { name: "State", value: gameState, inline: true },
      { name: "Memory (heap)", value: memory, inline: true },
      { name: "Locale / Mod", value: `${locale} · v${lmmVer}`, inline: true },
      { name: "GPU", value: gpu, inline: true },
      { name: "ClassLoaders", value: clCount, inline: true },
      { name: "Quarantined", value: quarantined, inline: true },
      { name: `Enabled mods (${modCount}) · Disabled (${disabledCount})`, value: "```\n" + enabledMods + "\n```", inline: false },
    ];
    if (recentOps) {
      fields.push({ name: "Recent actions", value: "```\n" + recentOps + "\n```", inline: false });
    }
    if (log) {
      fields.push({ name: "Log / Stacktrace / Latest crash", value: "```\n" + log + "\n```", inline: false });
    }

    const discordPayload = {
      allowed_mentions: { parse: [] },
      embeds: [
        {
          title: clamp(data.title, 180) || "Live Mod Manager — Bug Report",
          description: message,
          color: 0x10b981,
          fields,
          timestamp: new Date().toISOString(),
        },
      ],
    };

    const res = await fetch(env.DISCORD_WEBHOOK_URL, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(discordPayload),
    });

    if (!res.ok) {
      return jsonResponse({ error: `Discord rejected payload (${res.status})` }, 502);
    }
    return jsonResponse({ ok: true });
  },
};
