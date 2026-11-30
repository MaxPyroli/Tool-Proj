// Connecteur MCP de Tool Proj (déployé avec verify_jwt = false : la clé personnelle dans l'adresse fait foi).
// Adresse : <projet>.supabase.co/functions/v1/mcp/<clé>. La clé est fabriquée dans l'app (Mon compte → Accès pour Claude) ;
// la base ne garde que son empreinte SHA-256 ; les outils tournent avec les droits de la personne (public.mcp_call).
import { createClient } from "npm:@supabase/supabase-js@2";
import { encodeBase64 } from "jsr:@std/encoding@1/base64";
import { AuthError, handleMessage, integrationGuide } from "./mcp.js";

const sb = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, { auth: { persistSession: false } });

const sha256 = async (s: string) =>
  [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)))].map((b) => b.toString(16).padStart(2, "0")).join("");

const json = (body: unknown, status = 200, extra: Record<string, string> = {}) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json", "Cache-Control": "no-store", ...extra } });
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

// Images d'une tâche : la base donne les chemins (droits vérifiés), la fonction lit les fichiers du stockage privé.
// Fichier complet si < 900 Ko, sinon la vignette ; 3 images par défaut, 4 au plus.
const MAX_FULL = 900_000;
async function withPictures(data: { task_id: number; images: { id: number; path: string }[] }, limit: number) {
  const n = Math.min(Math.max(Number.isFinite(limit) && limit > 0 ? Math.floor(limit) : 3, 1), 4);
  const out = [];
  for (const img of (data.images ?? []).slice(0, n)) {
    let { data: blob } = await sb.storage.from("task-images").download(img.path);
    if (!blob || blob.size > MAX_FULL) {
      const t = await sb.storage.from("task-images").download(img.path.replace(/\.jpg$/, "_t.jpg"));
      if (t.data) blob = t.data;
    }
    if (!blob) continue;
    out.push({ id: img.id, mimeType: "image/jpeg", bytes: blob.size, data: encodeBase64(new Uint8Array(await blob.arrayBuffer())) });
  }
  return { task_id: data.task_id, total: (data.images ?? []).length, images: out };
}

// Capture d'un signalement (bucket privé « ticket-images ») : même principe que les images d'une tâche.
async function withTicketPicture(data: { ticket_id: number; images: { id: number; path: string }[] }) {
  const out = [];
  for (const img of (data.images ?? []).slice(0, 1)) {
    const { data: blob } = await sb.storage.from("ticket-images").download(img.path);
    if (!blob || blob.size > 1_500_000) continue;
    out.push({ id: img.id, mimeType: blob.type || "image/jpeg", bytes: blob.size, data: encodeBase64(new Uint8Array(await blob.arrayBuffer())) });
  }
  return { ticket_id: data.ticket_id, total: (data.images ?? []).length, images: out };
}

// Quand un signalement devient une tâche, sa capture est recopiée dans les images de la tâche (même rangement que l'app).
async function copyTicketPicture(path: string, taskId: number, projectId: number) {
  const { data: blob } = await sb.storage.from("ticket-images").download(path);
  if (!blob) return false;
  const dest = `${projectId}/${taskId}/${crypto.randomUUID()}.jpg`;
  for (const name of [dest, dest.replace(/\.jpg$/, "_t.jpg")]) {
    const { error } = await sb.storage.from("task-images").upload(name, blob, { contentType: blob.type || "image/jpeg", upsert: false });
    if (error) return false;
  }
  await sb.from("task_images").insert({ task_id: taskId, project_id: projectId, path: dest });
  return true;
}

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") return new Response(null, { status: 204, headers: { "Access-Control-Allow-Origin": "*", "Access-Control-Allow-Headers": "authorization, content-type, mcp-session-id, mcp-protocol-version", "Access-Control-Expose-Headers": "mcp-session-id", "Access-Control-Allow-Methods": "POST, GET, DELETE, OPTIONS" } });
  const last = new URL(req.url).pathname.split("/").filter(Boolean).pop() ?? "";
  const bearer = (req.headers.get("authorization") ?? "").replace(/^Bearer\s+/i, "");
  const token = last.startsWith("tp_") ? last : bearer.startsWith("tp_") ? bearer : "";
  if (!token) return json({ error: "Accès refusé : clé manquante." }, 401);
  if (req.method === "GET") return json({ error: "Méthode non gérée (pas de flux SSE)." }, 405);
  if (req.method === "DELETE") return json({ ok: true });
  if (req.method !== "POST") return json({ error: "Méthode non gérée." }, 405);

  const hash = await sha256(token);
  // une conversation = une session : numéro donné à l'ouverture (initialize), renvoyé ensuite par Claude à chaque requête
  const header = (req.headers.get("mcp-session-id") ?? "").toLowerCase();
  let sid = UUID.test(header) ? header : "";
  const call = async (tool: string, args: Record<string, unknown>) => {
    const { _session: _ignored, ...clean } = args; // jamais fourni par Claude : seul le serveur le pose
    const { data, error } = await sb.rpc("mcp_call", { p_token_hash: hash, p_tool: tool, p_args: sid ? { ...clean, _session: sid } : clean });
    if (error) throw new Error(error.message);
    if (data?.auth === false) throw new AuthError("Accès refusé");
    if (tool === "get_task_images") return await withPictures(data, Number(args.limit));
    if (tool === "get_ticket_images") return await withTicketPicture(data);
    if (tool === "get_intake_integration") return integrationGuide(data, "https://toolproj.panamedev.fr", Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_ANON_KEY") ?? "<clé publique de Tool Proj>");
    if (tool === "resolve_ticket" && data?.task_id && data?.image_path) {
      const { data: row } = await sb.from("tasks").select("project_id").eq("id", data.task_id).maybeSingle();
      const copied = row ? await copyTicketPicture(String(data.image_path), Number(data.task_id), Number(row.project_id)) : false;
      const { image_path: _p, ...rest } = data; return { ...rest, image_copied: copied };
    }
    return data;
  };

  let body: unknown;
  try { body = await req.json(); } catch { return json({ jsonrpc: "2.0", id: null, error: { code: -32700, message: "JSON illisible" } }, 400); }
  try {
    await call("ping", {}); // la clé doit être valable pour toute requête
    const opening = !Array.isArray(body) && (body as { method?: string })?.method === "initialize";
    if (opening) sid = crypto.randomUUID();
    const hdr = sid ? { "Mcp-Session-Id": sid } : {};
    if (Array.isArray(body)) {
      const out = (await Promise.all(body.map((m) => handleMessage(m, call)))).filter((r) => r !== null);
      return out.length ? json(out, 200, hdr) : new Response(null, { status: 202 });
    }
    const res = await handleMessage(body as never, call);
    return res ? json(res, 200, hdr) : new Response(null, { status: 202 });
  } catch (e) {
    if (e instanceof AuthError) return json({ error: "Accès refusé : clé inconnue, expirée ou révoquée." }, 401);
    console.error("mcp", (e as Error).message);
    return json({ jsonrpc: "2.0", id: null, error: { code: -32603, message: "Erreur interne" } }, 500);
  }
});
