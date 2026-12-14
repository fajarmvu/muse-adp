# Muse Space — Worker milik sendiri (ADP)

Server Muse Space untuk Muse ADP: Cloudflare Worker `muse-space-adp`
+ D1 `muse-space-adp` (binding `DB`). Protokol sama persis dengan yang
diharapkan client Android (`CloudflareSpaceClient`), jadi aplikasi cukup
menunjuk `baseUrl` ke Worker ini.

URL produksi: `https://muse-space-adp.faj4rt4.workers.dev`

## Endpoint

Semua endpoint wajib header `Authorization: Bearer <token room>`.
Request pertama untuk sebuah room mengikat SHA-256 token-nya di tabel
`rooms`; request berikutnya dengan token berbeda ditolak `401`.
Header `X-Muse-Client` tidak dipakai/diabaikan.

| Method | Path | Respons |
|---|---|---|
| GET | `/api/health?room=<room>` | `{ "ok": true, "room": "..." }` |
| GET | `/api/messages?room=<room>&after=<id>&limit=100` | `{ "messages": [ ... ] }` |
| POST | `/api/messages` body `{room, sender, role, text, mentions?}` | `201 { "message": {...} }` |
| DELETE | `/api/messages?room=<room>&id=<id>` | `{ "ok": true, "deleted": n }` |
| DELETE | `/api/messages?room=<room>` (tanpa `id`) | kosongkan room |

Pesan: `{ id, sender, role ("user"|"agent"), text, mentions: [..], createdAt }`
dengan `createdAt` epoch milidetik. Error selalu `{ "error": "..." }`.
Path/method lain → `404` JSON.

Batasan: room `^[a-z0-9][a-z0-9_-]{0,63}$`, token 8–256 karakter,
sender 1–64 karakter, text maks 20.000 karakter, mentions maks 20 item,
`limit` di-clamp 1–100.

## Retensi

Pesan disimpan **sampai dihapus user** (hapus per pesan atau kosongkan
room). Tidak ada penghapusan otomatis. Baris `rooms` (pengikat token)
tetap ada setelah room dikosongkan, supaya token room tidak bisa
diambil alih pihak lain; menghapus binding room hanya lewat D1 manual.

## Deploy ulang

Tanpa wrangler, lewat Cloudflare API (kredensial `custom.cloudflare`
dari Secure Vault, transient — jangan ditulis ke file):

1. Pastikan D1 `muse-space-adp` ada (`GET /accounts/{id}/d1/database`,
   buat bila belum ada via `POST` dengan `{"name":"muse-space-adp"}`).
2. Jalankan `schema.sql` via `POST /accounts/{id}/d1/database/{db_id}/query`
   dengan `{"sql": "<isi schema.sql>"}` (idempoten).
3. Upload Worker: `PUT /accounts/{id}/workers/scripts/muse-space-adp`
   multipart `metadata` (`main_module: worker.js`,
   `compatibility_date`, binding `{"type":"d1","name":"DB","id":<db_id>}`)
   + file `worker.js`.
4. Aktifkan subdomain: `POST /accounts/{id}/workers/scripts/muse-space-adp/subdomain`
   dengan `{"enabled": true}`.

Dengan wrangler (alternatif): `wrangler d1 create muse-space-adp`,
`wrangler d1 execute muse-space-adp --remote --file schema.sql`, lalu
`wrangler deploy worker.js --name muse-space-adp` dengan binding D1 `DB`
di `wrangler.toml`.
