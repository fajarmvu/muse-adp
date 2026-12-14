// Muse Space (ADP) — Cloudflare Worker + D1.
// Protokol mengikuti client Android (CloudflareSpaceClient):
//   GET    /api/health?room=<room>                  -> { ok: true, room }
//   GET    /api/messages?room=<room>&after=<id>&limit=100 -> { messages: [...] }
//   POST   /api/messages {room,sender,role,text,mentions?} -> { message: {...} }
//   DELETE /api/messages?room=<room>&id=<id>        -> hapus satu pesan
//   DELETE /api/messages?room=<room>                -> kosongkan room
// Auth: Authorization: Bearer <token room>. Request pertama untuk sebuah
// room mengikat SHA-256 token-nya; token berbeda sesudahnya -> 401.
// Header X-Muse-Client (bila dikirim client lama) diabaikan.
// Pesan disimpan sampai dihapus user (tanpa retensi otomatis).

const ROOM_RE = /^[a-z0-9][a-z0-9_-]{0,63}$/;
const MAX_TEXT = 20000;
const MAX_BODY = 65536;

function json(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "X-Content-Type-Options": "nosniff",
      "Cache-Control": "no-store",
      "Referrer-Policy": "no-referrer",
    },
  });
}

const err = (status, message) => json({ error: message }, status);

async function sha256Hex(text) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function timingSafeEqual(a, b) {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

// Validasi room + token, ikat hash token pada request pertama.
// Mengembalikan { room } atau { response } (error siap kirim).
async function authorize(env, request, room) {
  if (typeof room !== "string" || !ROOM_RE.test(room)) {
    return { response: err(400, "Room tidak valid") };
  }
  const auth = request.headers.get("Authorization") || "";
  const token = auth.startsWith("Bearer ") ? auth.slice(7).trim() : "";
  if (token.length < 8 || token.length > 256 || /\s/.test(token)) {
    return { response: err(401, "Token room wajib (8-256 karakter)") };
  }
  const hash = await sha256Hex(token);
  await env.DB.prepare(
    "INSERT OR IGNORE INTO rooms (room, token_hash, created_at) VALUES (?, ?, ?)"
  ).bind(room, hash, Date.now()).run();
  const row = await env.DB.prepare("SELECT token_hash FROM rooms WHERE room = ?")
    .bind(room).first();
  if (!row || !timingSafeEqual(row.token_hash, hash)) {
    return { response: err(401, "Token room salah") };
  }
  return { room };
}

function toMessage(row) {
  let mentions = [];
  try {
    const parsed = JSON.parse(row.mentions || "[]");
    if (Array.isArray(parsed)) mentions = parsed.filter((m) => typeof m === "string");
  } catch { /* mentions rusak -> kosong */ }
  return {
    id: row.id,
    sender: row.sender,
    role: row.role,
    text: row.text,
    mentions,
    createdAt: row.created_at,
  };
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const { pathname } = url;
    const method = request.method;

    try {
      if (pathname === "/api/health" && method === "GET") {
        const auth = await authorize(env, request, url.searchParams.get("room"));
        if (auth.response) return auth.response;
        return json({ ok: true, room: auth.room });
      }

      if (pathname === "/api/messages" && method === "GET") {
        const auth = await authorize(env, request, url.searchParams.get("room"));
        if (auth.response) return auth.response;
        const afterRaw = url.searchParams.get("after") ?? "0";
        const limitRaw = url.searchParams.get("limit") ?? "100";
        if (!/^\d+$/.test(afterRaw) || !/^\d+$/.test(limitRaw)) {
          return err(400, "Parameter after/limit harus numerik");
        }
        const after = Number(afterRaw);
        const limit = Math.min(100, Math.max(1, Number(limitRaw)));
        const { results } = await env.DB.prepare(
          "SELECT id, sender, role, text, mentions, created_at FROM messages " +
          "WHERE room = ? AND id > ? ORDER BY id ASC LIMIT ?"
        ).bind(auth.room, after, limit).all();
        return json({ messages: results.map(toMessage) });
      }

      if (pathname === "/api/messages" && method === "POST") {
        const length = Number(request.headers.get("Content-Length") || 0);
        if (length > MAX_BODY) return err(413, "Body terlalu besar");
        let body;
        try {
          body = await request.json();
        } catch {
          return err(400, "Body harus JSON");
        }
        if (!body || typeof body !== "object") return err(400, "Body harus JSON");
        const auth = await authorize(env, request, body.room);
        if (auth.response) return auth.response;

        const sender = typeof body.sender === "string" ? body.sender.trim() : "";
        const role = body.role === undefined ? "user" : body.role;
        const text = typeof body.text === "string" ? body.text : "";
        if (!sender || sender.length > 64) return err(400, "Sender tidak valid (1-64 karakter)");
        if (role !== "user" && role !== "agent") return err(400, "Role harus user/agent");
        if (!text.trim() || text.length > MAX_TEXT) {
          return err(400, `Text wajib, maks ${MAX_TEXT} karakter`);
        }
        let mentions = [];
        if (body.mentions !== undefined) {
          if (!Array.isArray(body.mentions) || body.mentions.length > 20 ||
              body.mentions.some((m) => typeof m !== "string" || m.length > 64)) {
            return err(400, "Mentions tidak valid");
          }
          mentions = body.mentions.map((m) => m.trim()).filter(Boolean);
        }

        const createdAt = Date.now();
        const inserted = await env.DB.prepare(
          "INSERT INTO messages (room, sender, role, text, mentions, created_at) " +
          "VALUES (?, ?, ?, ?, ?, ?) RETURNING id"
        ).bind(auth.room, sender, role, text, JSON.stringify(mentions), createdAt).first();
        return json({
          message: { id: inserted.id, sender, role, text, mentions, createdAt },
        }, 201);
      }

      if (pathname === "/api/messages" && method === "DELETE") {
        const auth = await authorize(env, request, url.searchParams.get("room"));
        if (auth.response) return auth.response;
        const idRaw = url.searchParams.get("id");
        let result;
        if (idRaw === null) {
          result = await env.DB.prepare("DELETE FROM messages WHERE room = ?")
            .bind(auth.room).run();
        } else {
          if (!/^\d+$/.test(idRaw) || Number(idRaw) < 1) {
            return err(400, "Parameter id harus numerik");
          }
          result = await env.DB.prepare("DELETE FROM messages WHERE room = ? AND id = ?")
            .bind(auth.room, Number(idRaw)).run();
        }
        return json({ ok: true, deleted: result.meta?.changes ?? 0 });
      }

      return err(404, "Endpoint tidak dikenal");
    } catch (e) {
      return err(500, "Kesalahan server");
    }
  },
};
