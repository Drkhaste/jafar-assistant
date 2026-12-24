/**
 * Jafar Cloudflare Worker — two roles in one deployment:
 *
 *  1) /gemini/*  -> authenticated reverse proxy to Google Gemini API.
 *     Lets the Android app reach Gemini from Iran through Cloudflare.
 *     Secrets: GEMINI_API_KEY (optional, can be injected here), PROXY_TOKEN.
 *
 *  2) /relay     -> authenticated WebSocket relay (Durable Object) between the
 *     Android app and pc/agent.py running on the user's laptop.
 *     Secret: TOKEN (>= 32 chars). Root path "/" is kept as an alias of /relay.
 */

const GEMINI_ORIGIN = "https://generativelanguage.googleapis.com";
const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "Content-Type, Authorization, X-Jafar-Token, x-goog-api-key",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
};

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", ...CORS },
  });
}

async function handleGemini(request, env, url) {
  const expected = env.PROXY_TOKEN || env.TOKEN;
  const supplied =
    request.headers.get("X-Jafar-Token") ||
    (request.headers.get("Authorization") || "").replace(/^Bearer\s+/i, "");
  if (!expected || expected.length < 16) {
    return json({ error: "Worker PROXY_TOKEN/TOKEN is not configured" }, 500);
  }
  if (supplied !== expected) {
    return json({ error: "unauthorized tunnel token" }, 401);
  }
  if (request.method !== "POST" && request.method !== "GET") {
    return json({ error: "method not allowed" }, 405);
  }
  const path = url.pathname.replace(/^\/gemini/, "") || "/";
  if (!path.startsWith("/v1beta/") && !path.startsWith("/v1/")) {
    return json({ error: "invalid Gemini API path" }, 400);
  }
  const key = env.GEMINI_API_KEY || request.headers.get("x-goog-api-key") || "";
  const headers = new Headers();
  headers.set("Content-Type", request.headers.get("Content-Type") || "application/json");
  if (key) headers.set("x-goog-api-key", key);
  const body = request.method === "GET" ? undefined : await request.text();
  let upstream;
  try {
    upstream = await fetch(GEMINI_ORIGIN + path + url.search, {
      method: request.method,
      headers,
      body,
    });
  } catch (e) {
    return json({ error: "upstream fetch failed: " + String(e) }, 502);
  }
  const outHeaders = new Headers();
  outHeaders.set("Content-Type", upstream.headers.get("Content-Type") || "application/json");
  outHeaders.set("Cache-Control", "no-store");
  for (const [k, v] of Object.entries(CORS)) outHeaders.set(k, v);
  return new Response(upstream.body, { status: upstream.status, headers: outHeaders });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS });
    }
    if (url.pathname === "/health") {
      return json({ ok: true, service: "jafar-relay" });
    }
    if (url.pathname === "/gemini" || url.pathname.startsWith("/gemini/")) {
      return handleGemini(request, env, url);
    }

    // Relay (WebSocket for pc/agent.py + HTTP RPC for the Android app)
    const token = env.TOKEN;
    if (!token || token.length < 32) {
      return json({ error: "Worker TOKEN secret must be at least 32 characters" }, 500);
    }
    const auth = request.headers.get("Authorization") || "";
    if (auth !== `Bearer ${token}`) {
      return json({ error: "unauthorized" }, 401);
    }
    const stub = env.RELAY.get(env.RELAY.idFromName("main"));
    return stub.fetch(request);
  },
};

export class Relay {
  constructor() {
    this.pending = new Map();
    this.agent = null;
  }

  async fetch(request) {
    const upgrade = request.headers.get("Upgrade");
    if (upgrade && upgrade.toLowerCase() === "websocket") {
      const pair = new WebSocketPair();
      const [client, server] = Object.values(pair);
      server.accept();
      if (this.agent) {
        try {
          this.agent.close(1000, "replaced");
        } catch (_) {}
      }
      this.agent = server;
      server.addEventListener("message", (event) => {
        let data;
        try {
          data = JSON.parse(event.data);
        } catch (_) {
          return;
        }
        const done = this.pending.get(data.id);
        if (done) {
          this.pending.delete(data.id);
          done(JSON.stringify(data));
        }
      });
      const detach = () => {
        if (this.agent === server) this.agent = null;
        for (const [, done] of this.pending) {
          done(JSON.stringify({ ok: false, error: "اتصال لپ‌تاپ قطع شد." }));
        }
        this.pending.clear();
      };
      server.addEventListener("close", detach);
      server.addEventListener("error", detach);
      return new Response(null, { status: 101, webSocket: client });
    }

    if (request.method !== "POST") {
      return json({ error: "POST required" }, 405);
    }
    if (!this.agent) {
      return json({ ok: false, out: "لپ‌تاپ وصل نیست." });
    }
    let payload;
    try {
      payload = await request.json();
    } catch (_) {
      return json({ error: "invalid JSON body" }, 400);
    }
    const id = crypto.randomUUID();
    const answer = new Promise((resolve) => {
      this.pending.set(id, resolve);
      setTimeout(() => {
        if (this.pending.delete(id)) {
          resolve(JSON.stringify({ ok: false, error: "پاسخی از لپ‌تاپ نرسید." }));
        }
      }, 115000);
    });
    try {
      this.agent.send(JSON.stringify({ ...payload, id }));
    } catch (_) {
      this.agent = null;
      this.pending.delete(id);
      return json({ ok: false, out: "لپ‌تاپ وصل نیست." });
    }
    const data = await answer;
    return new Response(data, {
      headers: { "Content-Type": "application/json; charset=utf-8", ...CORS },
    });
  }
}
