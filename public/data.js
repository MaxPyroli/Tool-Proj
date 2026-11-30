// Accès aux données : Supabase (auth, base Postgres protégée par RLS, temps réel).
import { createClient } from './vendor/supabase-js.js'; // supabase-js 2.117.2, copié dans l'app (aucun CDN)

const cfg = window.TOOL_PROJ_CONFIG || {};
export const configured = !!(cfg.supabaseUrl && cfg.supabaseKey);
export const allowSignup = cfg.allowSignup !== false;
// An expired or reused email link comes back with the error in the URL hash; read it before Supabase clears it.
const hashParams = new URLSearchParams(location.hash.replace(/^#/, ''));
const sb = configured ? createClient(cfg.supabaseUrl, cfg.supabaseKey, { auth: { flowType: 'implicit' } }) : null;

// Translate Supabase / Postgres errors into messages people can act on.
const MESSAGES = [
  [/tasks_type_check/i, "Le type « Idée » demande la mise à jour de la base : relance supabase/schema.sql dans le SQL Editor (tes données sont conservées)."],
  [/PGRST20[45]|42P01|42703|schema cache|does not exist.*(epics|description|priority)|relation "public\.(epics|project_links)"/i, "La base Supabase n'est pas à jour : relance le script supabase/schema.sql dans le SQL Editor (tes données sont conservées)."],
  [/email_provider_disabled|Email logins are disabled/i, 'La connexion par email est désactivée dans Supabase (Authentication → Sign In / Providers → Email).'],
  [/Signups not allowed|otp_disabled/i, "Aucun compte avec cet email. Demande à un admin de t'inviter."],
  [/expired|invalid.*(token|otp|link)|(token|otp|link).*invalid/i, 'Ce code ou ce lien a expiré ou a déjà servi. Demande-en un nouveau.'],
  [/only request this after|over_email_send_rate_limit|rate limit/i, "Trop d'emails demandés. Attends un peu avant de réessayer."],
  [/passkey_disabled|Passkeys are disabled/i, "Les clés d'accès ne sont pas activées dans Supabase (voir le README)."],
  [/CEREMONY_ABORTED|NotAllowedError|not allowed|timed out|cancel/i, "Clé d'accès annulée, ou aucune clé pour ce site sur cet appareil."],
  [/passkey.*not found|credential.*not found|webauthn_credential/i, "Cette clé d'accès n'est plus reconnue. Connecte-toi par email puis recrée-la."],
  [/duplicate key.*username|profiles_username_key/i, 'Cet identifiant est déjà pris.'],
  [/profiles_username_check/i, 'Identifiant : 3 à 32 caractères, lettres minuscules, chiffres, . _ - uniquement.'],
  [/row-level security|permission denied/i, "Tu n'as pas les droits pour faire ça."],
  [/violates check constraint/i, 'Valeur invalide.'],
  [/Failed to fetch|NetworkError|Load failed/i, 'Pas de connexion. Réessaie quand tu seras en ligne.'],
];
function translate(error) {
  const raw = [error?.code, error?.name, error?.message || String(error)].filter(Boolean).join(' ');
  const known = MESSAGES.find(([re]) => re.test(raw));
  return known ? known[1] : error?.message || String(error);
}
function fail(error) { throw new Error(translate(error)); }
const ok = ({ data, error }) => { if (error) fail(error); return data; };

// ---------- auth (no passwords: email link / code, or passkey) ----------

/** Message to show when the user arrives from an email link that no longer works. */
export const urlAuthError = hashParams.get('error_description') ? translate({ code: hashParams.get('error_code'), message: hashParams.get('error_description') }) : '';

const profileDto = (p, user) => p && {
  id: p.id, username: p.username, displayName: p.display_name,
  avatarEmoji: p.avatar_emoji || '', avatarColor: p.avatar_color || '',
  onboarded: user?.user_metadata?.onboarded === true,
};

export async function currentUser() {
  const { data: { session } } = await sb.auth.getSession();
  if (!session) return null;
  const p = ok(await sb.from('profiles').select('*').eq('id', session.user.id).maybeSingle());
  return profileDto(p, session.user);
}

/** Notifies sign-in / sign-out, including from another tab (e.g. the email link opened in a new tab). */
export function onAuth(cb) {
  sb.auth.onAuthStateChange((event) => { if (event === 'SIGNED_IN' || event === 'SIGNED_OUT') setTimeout(() => cb(event), 0); });
}

const redirectTo = () => location.origin + location.pathname;

/** Emails a sign-in link (and a code, if the email template includes it). Creates the account on first use. */
export async function sendEmailLink(email) {
  email = (email || '').trim();
  if (!/^\S+@\S+\.\S+$/.test(email)) throw new Error('Adresse email invalide.');
  ok(await sb.auth.signInWithOtp({ email, options: { shouldCreateUser: allowSignup, emailRedirectTo: redirectTo() } }));
}

export async function verifyEmailCode(email, code) {
  ok(await sb.auth.verifyOtp({ email: email.trim(), token: code.replace(/\s/g, ''), type: 'email' }));
  return currentUser();
}

export const passkeysSupported = () => !!window.PublicKeyCredential && window.isSecureContext;

export async function signInWithPasskey() {
  ok(await sb.auth.signInWithPasskey());
  return currentUser();
}

function deviceName() {
  const ua = navigator.userAgent;
  const device = /iPhone/.test(ua) ? 'iPhone' : /iPad/.test(ua) ? 'iPad' : /Android/.test(ua) ? 'Android'
    : /Mac OS X/.test(ua) ? 'Mac' : /Windows/.test(ua) ? 'Windows' : /Linux/.test(ua) ? 'Linux' : 'Appareil';
  const browser = /Edg\//.test(ua) ? 'Edge' : /Firefox\//.test(ua) ? 'Firefox' : /Chrome\//.test(ua) ? 'Chrome' : /Safari\//.test(ua) ? 'Safari' : '';
  return browser ? `${device} · ${browser}` : device;
}

/** Creates a passkey for the signed-in user on this device. */
export async function addPasskey() {
  const created = ok(await sb.auth.registerPasskey());
  if (created?.id) await sb.auth.passkey.update({ passkeyId: created.id, friendlyName: deviceName() }).catch(() => {});
}

/** Dernier projet ouvert, propre à la personne (suit le compte sur tous ses appareils). Jamais bloquant : sans la table, on renvoie vide. */
export async function listOpens() {
  try { const { data, error } = await sb.from('project_opens').select('project_id, opened_at'); if (error) return {}; return Object.fromEntries((data || []).map((r) => [r.project_id, Date.parse(r.opened_at)])); } catch { return {}; }
}
export async function markOpened(projectId) {
  try { await sb.from('project_opens').upsert({ project_id: projectId, opened_at: new Date().toISOString() }, { onConflict: 'project_id,user_id' }); } catch { /* sans importance */ }
}
/** Historique des notifications de la personne (jamais bloquant : sans la table, liste vide). */
export async function listNotifications() {
  try { const { data, error } = await sb.from('notifications').select('id, title, body, url, read_at, created_at').order('created_at', { ascending: false }).limit(60); return error ? [] : (data || []); } catch { return []; }
}
export async function markNotificationsRead() {
  try { await sb.from('notifications').update({ read_at: new Date().toISOString() }).is('read_at', null); } catch { /* sans importance */ }
}
export async function listPasskeys() { return ok(await sb.auth.passkey.list()) || []; }
export async function deletePasskey(id) { ok(await sb.auth.passkey.delete({ passkeyId: id })); }

export async function signOut() { await sb.auth.signOut(); }

// ---------- accès pour Claude (connecteur) ----------
const hex = (buf) => [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, '0')).join('');
/** Makes a personal key in the browser; only its SHA-256 fingerprint is sent to the database. Returns the key (shown once). */
export async function createClaudeAccess(label, canWrite) {
  const bytes = crypto.getRandomValues(new Uint8Array(32));
  const token = 'tp_' + btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  const hash = hex(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(token)));
  ok(await sb.from('claude_tokens').insert({ label: (label || '').trim().slice(0, 60), token_hash: hash, can_write: !!canWrite }));
  return { token, url: `${cfg.supabaseUrl}/functions/v1/mcp/${token}` };
}
export async function listClaudeAccess() {
  return ok(await sb.from('claude_tokens').select('id,label,can_write,expires_at,created_at,last_used_at').order('created_at', { ascending: false }));
}
export async function revokeClaudeAccess(id) { ok(await sb.from('claude_tokens').delete().eq('id', id)); }

// ---------- notifications (Web Push) ----------
/** Saves this device's push subscription for the signed-in person (replaces an older one with the same address). */
export async function savePushSubscription(userId, sub) {
  const j = sub.toJSON();
  ok(await sb.from('push_subscriptions').delete().eq('endpoint', j.endpoint));
  ok(await sb.from('push_subscriptions').insert({ user_id: userId, endpoint: j.endpoint, p256dh: j.keys?.p256dh, auth: j.keys?.auth }));
}
export async function deletePushSubscription(endpoint) { ok(await sb.from('push_subscriptions').delete().eq('endpoint', endpoint)); }
export async function hasPushSubscription(endpoint) {
  const rows = ok(await sb.from('push_subscriptions').select('id').eq('endpoint', endpoint).limit(1));
  return rows.length > 0;
}
export async function pushTest() { return ok(await sb.rpc('push_test')); }

const USERNAME_RE = /^[a-z0-9._-]{3,32}$/;

export async function updateProfile(userId, { displayName, username, avatarEmoji, avatarColor }) {
  const row = { display_name: (displayName || '').trim() };
  if (!row.display_name) throw new Error('Choisis un nom affiché.');
  if (avatarEmoji !== undefined) row.avatar_emoji = avatarEmoji || null;
  if (avatarColor !== undefined) row.avatar_color = avatarColor || null;
  if (username !== undefined) {
    row.username = username.trim().toLowerCase().replace(/^@/, '');
    if (!USERNAME_RE.test(row.username)) throw new Error('Identifiant : 3 à 32 caractères, lettres minuscules, chiffres, . _ - uniquement.');
  }
  const p = ok(await sb.from('profiles').update(row).eq('id', userId).select().single());
  const { data: { user } } = await sb.auth.getUser();
  return profileDto(p, user);
}

/** Saves the first-login choices (name, username) and remembers that the welcome step is done. */
export async function completeOnboarding(userId, fields) {
  await updateProfile(userId, fields);
  ok(await sb.auth.updateUser({ data: { onboarded: true } }));
  return currentUser();
}

// ---------- projects ----------

function summary(p, me) {
  const tasks = p.tasks || [];
  const total = tasks.length, done = tasks.filter((t) => t.status === 'done').length;
  const members = (p.memberships || []).map((m) => ({
    id: m.user_id, role: m.role, displayName: m.profiles?.display_name ?? '?', username: m.profiles?.username ?? '',
    avatarEmoji: m.profiles?.avatar_emoji || '', avatarColor: m.profiles?.avatar_color || '',
  }))
    .sort((a, b) => (a.role === b.role ? a.displayName.localeCompare(b.displayName) : a.role === 'admin' ? -1 : 1));
  return {
    id: p.id, name: p.name, description: p.description, emoji: p.emoji, color: p.color, status: p.status,
    typeColors: p.type_colors || {},
    dueDate: p.due_date, createdAt: p.created_at, updatedAt: p.updated_at,
    role: members.find((m) => m.id === me)?.role ?? null,
    manualProgress: p.manual_progress,
    progress: p.manual_progress, // set by admins: upcoming tasks shouldn't make the project look less advanced
    tasks: { total, done },
    noteCount: p.notes?.[0]?.count ?? 0,
    members,
  };
}

const PROJECT_SELECT = '*, memberships(role, user_id, profiles(*)), tasks(status), notes(count)';

export async function listProjects(me) {
  const rows = ok(await sb.from('projects').select(PROJECT_SELECT));
  // ordre alphabétique fixe (accents et majuscules ignorés) : un projet ne change jamais de place quand on le modifie
  return rows.map((p) => summary(p, me)).sort((a, b) => a.name.localeCompare(b.name, 'fr', { sensitivity: 'base', numeric: true }) || a.id - b.id);
}

const taskDto = (t, images = []) => ({
  images,
  id: t.id, title: t.title, description: t.description ?? '', status: t.status === 'doing' ? 'todo' : t.status, // l'ancien statut « en cours » n'existe plus : il est lu comme « à faire »
    type: t.type ?? 'task', priority: t.priority ?? 'normal',
  epicId: t.epic_id ?? null, position: t.position, assigneeId: t.assignee_id, createdAt: t.created_at, doneAt: t.done_at,
});
const linkDto = (l) => ({ id: l.id, label: l.label, url: l.url, position: l.position });
const epicDto = (e) => ({ id: e.id, title: e.title, description: e.description, horizon: e.horizon === 'next' ? 'later' : e.horizon, position: e.position, createdAt: e.created_at });
const noteDto = (n, me) => ({
  id: n.id, text: n.text, color: n.color, x: n.x, y: n.y, z: n.z, createdBy: n.created_by,
  author: n.author?.display_name ?? null, createdAt: n.created_at, updatedAt: n.updated_at,
  votes: n.note_votes.length, voted: n.note_votes.some((v) => v.user_id === me),
});

export async function getProject(id, me) {
  const [p, tasks, epics, links, notes, activity, imgRows, intakeRow, ticketRows] = await Promise.all([
    sb.from('projects').select(PROJECT_SELECT).eq('id', id).maybeSingle().then(ok),
    sb.from('tasks').select('*').eq('project_id', id).order('position').order('id').then(ok),
    sb.from('epics').select('*').eq('project_id', id).order('position').order('id').then(ok),
    sb.from('project_links').select('*').eq('project_id', id).order('position').order('id').then(ok),
    sb.from('notes').select('*, author:profiles!notes_created_by_fkey(display_name), note_votes(user_id)').eq('project_id', id).order('z').order('id').then(ok),
    sb.from('activity').select('id, message, created_at, profiles(display_name)').eq('project_id', id).order('id', { ascending: false }).limit(30).then(ok),
    sb.from('task_images').select('id, task_id, path').eq('project_id', id).order('id').then((r) => (r.error ? [] : r.data)), // tolerates a database without images yet
    sb.from('intake_forms').select('enabled, token, intro').eq('project_id', id).maybeSingle().then((r) => (r.error ? null : r.data)), // formulaire public (tolère une base sans)
    sb.from('tickets').select('id, kind, title, body, email, image_path, status, task_id, created_at').eq('project_id', id).order('id', { ascending: false }).limit(200).then((r) => (r.error ? [] : r.data)),
  ]);
  const imagesOf = {};
  for (const i of imgRows) (imagesOf[i.task_id] ||= []).push({ id: i.id, path: i.path });
  if (!p) throw new Error('Projet introuvable.');
  const project = summary(p, me);
  return {
    project,
    members: project.members,
    tasks: tasks.map((t) => taskDto(t, imagesOf[t.id] || [])),
    epics: epics.map(epicDto),
    links: links.map(linkDto),
    notes: notes.map((n) => noteDto(n, me)),
    activity: activity.map((a) => ({ id: a.id, message: a.message, createdAt: a.created_at, user: a.profiles?.display_name })),
    intake: intakeRow ? { enabled: intakeRow.enabled, token: intakeRow.token, intro: intakeRow.intro } : null,
    tickets: ticketRows.map((t) => ({ id: t.id, kind: t.kind, title: t.title, body: t.body, email: t.email, imagePath: t.image_path, status: t.status, taskId: t.task_id, createdAt: t.created_at })),
  };
}

export async function createProject(f) {
  return ok(await sb.rpc('create_project', { p_name: f.name, p_description: f.description || '', p_emoji: f.emoji || '🚀', p_color: f.color, p_status: f.status }));
}

export async function updateProject(id, f) {
  const row = {};
  if (f.name !== undefined) row.name = f.name.trim();
  if (f.description !== undefined) row.description = f.description.trim();
  if (f.emoji !== undefined) row.emoji = f.emoji.trim() || '🚀';
  if (f.color !== undefined) row.color = f.color;
  if (f.status !== undefined) row.status = f.status;
  if (f.manualProgress !== undefined) row.manual_progress = Math.max(0, Math.min(100, Math.round(Number(f.manualProgress) || 0)));
  if (f.dueDate !== undefined) row.due_date = f.dueDate || null;
  if (f.typeColors !== undefined) row.type_colors = f.typeColors;
  const data = ok(await sb.from('projects').update(row).eq('id', id).select('id'));
  if (!data.length) throw new Error("Tu n'as pas les droits pour modifier ce projet.");
}

export async function deleteProject(id) {
  const imgs = (await sb.from('task_images').select('path').eq('project_id', id)).data || [];
  const data = ok(await sb.from('projects').delete().eq('id', id).select('id'));
  if (!data.length) throw new Error("Tu n'as pas les droits pour supprimer ce projet.");
  await removeImageFiles(imgs); // files of the deleted project (best effort)
}

// ---------- members ----------

export async function addMember(pid, username, role) { ok(await sb.rpc('add_member', { p_project: pid, p_username: username, p_role: role })); }
export async function setRole(pid, userId, role) { ok(await sb.from('memberships').update({ role }).eq('project_id', pid).eq('user_id', userId)); }
export async function removeMember(pid, userId) { ok(await sb.from('memberships').delete().eq('project_id', pid).eq('user_id', userId)); }

export async function searchUsers(term) {
  const q = term.replace(/[%_,()]/g, '');
  const rows = ok(await sb.from('profiles').select('*').or(`username.ilike.%${q}%,display_name.ilike.%${q}%`).order('display_name').limit(10));
  return rows.map((r) => profileDto(r));
}

// ---------- tasks ----------

function taskRow(f) {
  const row = {};
  if (f.title !== undefined) { row.title = f.title.trim().slice(0, 200); if (!row.title) throw new Error('Donne un titre.'); }
  if (f.description !== undefined) row.description = f.description.trim().slice(0, 5000);
  if (f.status !== undefined) row.status = f.status;
  if (f.type !== undefined) row.type = f.type;
  if (f.priority !== undefined) row.priority = f.priority;
  if (f.position !== undefined) row.position = f.position;
  if (f.assigneeId !== undefined) row.assignee_id = f.assigneeId || null;
  if (f.epicId !== undefined) row.epic_id = f.epicId ? Number(f.epicId) : null;
  return row;
}

export async function addTask(pid, f, tasks) {
  const position = Math.max(0, ...tasks.map((t) => t.position)) + 1;
  return ok(await sb.from('tasks').insert({ project_id: pid, status: 'todo', position, ...taskRow(f) }).select('id').single()).id;
}

export async function updateTask(id, f) { ok(await sb.from('tasks').update(taskRow(f)).eq('id', id)); }

export async function deleteTask(id) {
  const imgs = (await sb.from('task_images').select('id, path').eq('task_id', id)).data || []; // read now: the screen may be out of date
  ok(await sb.from('tasks').delete().eq('id', id));
  await removeImageFiles(imgs); // the rows disappeared with the task: now the files (best effort)
}

// ---------- images des tâches ----------
const IMG_BUCKET = 'task-images';
const thumbPath = (path) => path.replace(/\.jpg$/, '_t.jpg');

/** Short-lived web addresses for private images: { path: url } (thumbnails when `thumbs`, else full size). */
export async function signImages(paths, thumbs = true) {
  if (!paths.length) return {};
  const names = paths.map((p) => (thumbs ? thumbPath(p) : p));
  const { data, error } = await sb.storage.from(IMG_BUCKET).createSignedUrls(names, 3600);
  if (error) throw new Error(error.message);
  return Object.fromEntries(paths.map((p, i) => [p, data[i]?.signedUrl || '']));
}

/** Uploads one prepared image ({ full, thumb } blobs) to a task and records it. */
export async function addTaskImage(pid, taskId, { full, thumb }) {
  const path = `${pid}/${taskId}/${crypto.randomUUID()}.jpg`;
  const bucket = sb.storage.from(IMG_BUCKET);
  for (const [name, blob] of [[path, full], [thumbPath(path), thumb]]) {
    const { error } = await bucket.upload(name, blob, { contentType: 'image/jpeg', cacheControl: '3600', upsert: false });
    if (error) { await bucket.remove([path, thumbPath(path)]); throw new Error(error.message); }
  }
  const { data, error } = await sb.from('task_images').insert({ task_id: taskId, project_id: pid, path }).select('id, path').single();
  if (error) { await bucket.remove([path, thumbPath(path)]); throw new Error(error.message); }
  return data;
}

async function removeImageFiles(images) {
  if (!images.length) return;
  await sb.storage.from(IMG_BUCKET).remove(images.flatMap((i) => [i.path, thumbPath(i.path)])); // best effort
}
export async function deleteTaskImage(img) {
  ok(await sb.from('task_images').delete().eq('id', img.id));
  await removeImageFiles([img]);
}

// ---------- notes ----------

const clamp = (v) => Math.max(0, Math.min(3000, Math.round(Number(v) || 0)));
const topZ = (notes) => Math.max(0, ...notes.map((n) => n.z)) + 1;

export async function addNote(pid, { text, color, x, y }, notes) {
  ok(await sb.from('notes').insert({ project_id: pid, text: text.trim(), color, x: clamp(x), y: clamp(y), z: topZ(notes) }));
}

export async function updateNote(id, f, notes) {
  const row = {};
  if (f.text !== undefined) row.text = f.text.trim();
  if (f.color !== undefined) row.color = f.color;
  if (f.x !== undefined) row.x = clamp(f.x);
  if (f.y !== undefined) row.y = clamp(f.y);
  if (f.front) row.z = topZ(notes);
  if (f.z !== undefined) row.z = Math.round(f.z);
  ok(await sb.from('notes').update(row).eq('id', id));
  return row;
}

/** Moves several post-it at once: [{id, x, y}]. */
export async function moveNotes(items) {
  const results = await Promise.all(items.map((i) => sb.from('notes').update({ x: clamp(i.x), y: clamp(i.y) }).eq('id', i.id)));
  results.forEach((r) => { if (r.error) fail(r.error); });
}

export async function deleteNote(id) { ok(await sb.from('notes').delete().eq('id', id)); }

export async function toggleVote(note, me) {
  if (note.voted) ok(await sb.from('note_votes').delete().eq('note_id', note.id).eq('user_id', me));
  else ok(await sb.from('note_votes').insert({ note_id: note.id }));
}

/** Turns an idea into a task; the post-it stays on the wall. */
// ---------- links (GitHub, Supabase, Claude, maquette, site…) ----------

/** Accepts "github.com/x/y" too; only http(s) links are kept. */
export function cleanUrl(raw) {
  let u = (raw || '').trim();
  if (!u) throw new Error("Colle l'adresse du lien.");
  if (!/^[a-z][a-z0-9+.-]*:/i.test(u)) u = 'https://' + u;
  let parsed;
  try { parsed = new URL(u); } catch { throw new Error("Cette adresse n'est pas valide."); }
  if (!/^https?:$/.test(parsed.protocol) || !parsed.hostname.includes('.')) throw new Error("L'adresse doit commencer par http:// ou https://.");
  return parsed.href.slice(0, 500);
}

export async function addLink(pid, { label, url }, links) {
  const position = Math.max(0, ...links.map((l) => l.position)) + 1;
  ok(await sb.from('project_links').insert({ project_id: pid, label: (label || '').trim().slice(0, 80), url: cleanUrl(url), position }));
}
export async function updateLink(id, { label, url }) {
  ok(await sb.from('project_links').update({ label: (label || '').trim().slice(0, 80), url: cleanUrl(url) }).eq('id', id));
}
export async function deleteLink(id) { ok(await sb.from('project_links').delete().eq('id', id)); }

// ---------- epics (grands chantiers) ----------

function epicRow(f) {
  const row = {};
  if (f.title !== undefined) { row.title = f.title.trim().slice(0, 200); if (!row.title) throw new Error('Donne un titre au chantier.'); }
  if (f.description !== undefined) row.description = f.description.trim().slice(0, 5000);
  if (f.horizon !== undefined) row.horizon = f.horizon;
  if (f.position !== undefined) row.position = f.position;
  return row;
}

export async function addEpic(pid, f, epics) {
  const position = Math.max(0, ...epics.map((e) => e.position)) + 1;
  return ok(await sb.from('epics').insert({ project_id: pid, horizon: 'now', position, ...epicRow(f) }).select('id').single()).id;
}
export async function updateEpic(id, f) { ok(await sb.from('epics').update(epicRow(f)).eq('id', id)); }
/** Deletes a chantier. Its tasks are kept (out of any chantier) unless `taskIds` lists the ones to delete with it (images included). */
export async function deleteEpic(id, taskIds = []) {
  for (const t of taskIds) await deleteTask(t);
  ok(await sb.from('epics').delete().eq('id', id));
}

/** Turns a post-it into a chantier or an item (task, bug, improvement), then removes it from the wall. */
export async function convertNote(pid, note, kind, data) {
  const [first, ...rest] = note.text.trim().split('\n');
  const title = (first || '').trim().slice(0, 200) || 'Idée sans titre';
  const description = rest.join('\n').trim();
  if (kind === 'epic') await addEpic(pid, { title, description }, data.epics);
  else await addTask(pid, { title, description, type: kind }, data.tasks);
  await deleteNote(note.id);
  return title;
}

// ---------- realtime ----------

/** Calls onChange whenever teammates change something in the project. Returns an unsubscribe function. */
export function subscribeProject(pid, onChange) {
  const ch = sb.channel(`project-${pid}`);
  for (const table of ['tasks', 'epics', 'project_links', 'notes', 'memberships', 'task_images']) {
    ch.on('postgres_changes', { event: '*', schema: 'public', table, filter: `project_id=eq.${pid}` }, onChange);
  }
  ch.on('postgres_changes', { event: '*', schema: 'public', table: 'projects', filter: `id=eq.${pid}` }, onChange);
  ch.on('postgres_changes', { event: '*', schema: 'public', table: 'note_votes' }, onChange);
  ch.subscribe();
  return () => sb.removeChannel(ch);
}

// ---------- formulaire public (signalements des utilisateurs de l'app) ----------

/** Active / coupe le formulaire d'un projet, ou renouvelle son lien (admin). Renvoie { enabled, token, intro }. */
export async function setIntake(projectId, { enabled = null, rotate = false } = {}) {
  const r = ok(await sb.rpc('intake_set', { p_project: projectId, p_enabled: enabled, p_rotate: rotate }));
  return { enabled: r.enabled, token: r.token, intro: r.intro };
}
export async function setIntakeIntro(projectId, intro) { ok(await sb.from('intake_forms').update({ intro: intro.slice(0, 300) }).eq('project_id', projectId)); }
export async function updateTicket(id, f) { const row = {}; if (f.status) row.status = f.status; if (f.taskId !== undefined) row.task_id = f.taskId; ok(await sb.from('tickets').update(row).eq('id', id)); }
export async function deleteTicket(id, imagePath) { ok(await sb.from('tickets').delete().eq('id', id)); if (imagePath) await sb.storage.from('ticket-images').remove([imagePath]).catch(() => {}); }
/** Lien de la capture d'écran jointe à un signalement (dossier privé, 1 h). */
export async function ticketImageUrl(path) {
  const { data, error } = await sb.storage.from('ticket-images').createSignedUrl(path, 3600);
  if (error) throw new Error(error.message); return data?.signedUrl || '';
}
