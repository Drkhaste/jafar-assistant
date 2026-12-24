export default {
  fetch(req, env) {
    if (!env.TOKEN || env.TOKEN.length < 32 || req.headers.get("Authorization") !== `Bearer ${env.TOKEN}`)
      return new Response("unauthorized", { status: 401 });
    return env.RELAY.get(env.RELAY.idFromName("main")).fetch(req);
  },
};
export class Relay {
  pending = new Map();
  async fetch(req) {
    if (req.headers.get("Upgrade") === "websocket") {
      const [client, server] = Object.values(new WebSocketPair());
      server.accept();
      this.agent?.close(1000);
      this.agent = server;
      server.addEventListener("message", (e) => this.pending.get(JSON.parse(e.data).id)?.(e.data));
      server.addEventListener("close", () => { if (this.agent === server) this.agent = null; });
      return new Response(null, { status: 101, webSocket: client });
    }
    const offline = () => Response.json({ out: "لپ‌تاپ وصل نیست." });
    if (!this.agent) return offline();
    const { type, cmd } = await req.json();
    const id = crypto.randomUUID();
    let timer;
    const answer = new Promise((done) => {
      this.pending.set(id, done);
      timer = setTimeout(() => done(JSON.stringify({ out: "پاسخی از لپ‌تاپ نرسید." })), 55000);
    });
    try { this.agent.send(JSON.stringify({ id, type, cmd })); } catch { this.agent = null; clearTimeout(timer); return offline(); }
    const data = await answer;
    clearTimeout(timer);
    this.pending.delete(id);
    return new Response(data, { headers: { "Content-Type": "application/json" } });
  }
}
