'use strict';
// The iPhone side's pages. They use the Android app's own words (from /api/texts) and add only
// what is particular to iPhones, so a profile screen reads the same on both.

const $ = (sel) => document.querySelector(sel);
const main = $('#main');
const params = new URLSearchParams(location.search);

const lang = (navigator.language || 'he').toLowerCase().startsWith('he') ||
  (navigator.language || '').toLowerCase().startsWith('iw') || !navigator.language ? 'iw' : 'en';
document.documentElement.lang = lang === 'iw' ? 'he' : 'en';
document.documentElement.dir = lang === 'iw' ? 'rtl' : 'ltr';

// Words only the iPhone side needs
const OWN = {
  iw: {
    setup_title: 'הגדרה ראשונה', setup_desc: 'בחר סיסמת מנהל. מי שמחזיק בה מנהל את כל המכשירים.',
    sign_in: 'כניסה', wrong_password: 'סיסמה שגויה', devices: 'מכשירים',
    no_devices: 'עדיין אין מכשירים. התקן את פרופיל ההרשמה על אייפון כדי להוסיף אותו.',
    push_cert: 'תעודת Push של Apple', push_cert_ok: 'תעודה הועלתה',
    push_cert_desc: 'הדבק את התעודה (push.pem) ואחריה את המפתח הפרטי שלה, שניהם בפורמט PEM.',
    upload: 'העלה', enroll_profile: 'פרופיל הרשמה',
    enroll_desc: 'פתח את הקובץ באייפון (או התקן אותו דרך Apple Configurator) כדי להכניס אותו לניהול.',
    download: 'הורד', supervised: 'מפוקח', not_supervised: 'המכשיר לא מפוקח: חלק גדול מההגבלות (מסומנות) לא יחולו עליו, ואפשר להסיר את הניהול ממנו.',
    last_seen: 'נראה לאחרונה', refresh: 'רענן פרטים ואפליקציות', resend: 'שלח שוב את כל ההגדרות',
    time_zone: 'אזור זמן (ללוח הזמנים)', device_name: 'שם המכשיר', save: 'שמור', saved: 'נשמר',
    general_restrictions: 'הגבלות כלליות', general_restrictions_desc: 'חלות על המכשיר בכל פרופיל.',
    shortcuts_desc: 'סמל במסך הבית של האייפון שמפעיל פרופיל, ואם תרצה — לזמן קבוע. הוא מותקן על המכשיר מיד.',
    apps: 'אפליקציות', search_apps: 'חיפוש אפליקציה', no_apps: 'רשימת האפליקציות עוד לא התקבלה מהמכשיר.',
    hide_app: 'הסתר וחסום',
    inherent: 'כבר כך באייפון', unsupported: 'לא אפשרי באייפון', supervision: 'דורש מכשיר מפוקח',
    last_error: 'שגיאה אחרונה מהמכשיר', logout: 'יציאה', admin_password: 'סיסמת מנהל',
    change_admin_password: 'שינוי סיסמת מנהל', device_tab: 'מכשיר', device_states: 'מכשיר',
    lift_now: 'בטל כל עוד הפרופיל פעיל', lifted: 'מבוטל כרגע', allowed_to_lift: 'הגבלות כלליות שמותר לך לבטל',
    may_lift_title: 'מי רשאי לבטל', no_restrictions: 'אין הגבלות', enter_password: 'הזן סיסמה',
    not_enrolled: 'המכשיר עזב את הניהול', remove_device: 'הסר מהרשימה', label: 'שם הסמל (לא חובה)',
    signed_in_as: 'פרופיל', setup_steps: 'הגדרת השרת', guide: 'מדריך ההתקנה נמצא ב־ios/README.md',
    session_ended: 'הפרופיל שלך כבר לא פעיל. היכנס מחדש.',
    try_later: 'יותר מדי ניסיונות. נסה שוב בעוד כמה דקות.',
  },
  en: {
    setup_title: 'First-time setup', setup_desc: 'Choose an admin password. Whoever has it manages every device.',
    sign_in: 'Sign in', wrong_password: 'Wrong password', devices: 'Devices',
    no_devices: 'No devices yet. Install the enrollment profile on an iPhone to add it.',
    push_cert: 'Apple push certificate', push_cert_ok: 'Certificate uploaded',
    push_cert_desc: 'Paste the certificate (push.pem) followed by its private key, both PEM.',
    upload: 'Upload', enroll_profile: 'Enrollment profile',
    enroll_desc: 'Open the file on the iPhone (or install it with Apple Configurator) to bring it under management.',
    download: 'Download', supervised: 'Supervised', not_supervised: 'This device is not supervised: many restrictions (marked) do not apply to it, and management can be removed from it.',
    last_seen: 'Last seen', refresh: 'Refresh details and apps', resend: 'Send every setting again',
    time_zone: 'Time zone (for schedules)', device_name: 'Device name', save: 'Save', saved: 'Saved',
    general_restrictions: 'General restrictions', general_restrictions_desc: 'Apply on this device whatever profile is on.',
    shortcuts_desc: 'An icon on the iPhone\'s home screen that turns a profile on, for a set time if you like. It is installed on the device right away.',
    apps: 'Apps', search_apps: 'Search apps', no_apps: 'The device has not sent its apps yet.',
    hide_app: 'Hide and block',
    inherent: 'Already so on iPhone', unsupported: 'Not possible on iPhone', supervision: 'Needs a supervised device',
    last_error: 'Last error from the device', logout: 'Sign out', admin_password: 'Admin password',
    change_admin_password: 'Change admin password', device_tab: 'Device', device_states: 'Device',
    lift_now: 'Lift while the profile is on', lifted: 'Lifted now', allowed_to_lift: 'General restrictions you may lift',
    may_lift_title: 'Who may lift it', no_restrictions: 'No restrictions', enter_password: 'Enter password',
    not_enrolled: 'This device left management', remove_device: 'Remove from the list', label: 'Icon name (optional)',
    signed_in_as: 'Profile', setup_steps: 'Server setup', guide: 'The setup guide is in ios/README.md',
    session_ended: 'Your profile is no longer on. Sign in again.',
    try_later: 'Too many attempts. Try again in a few minutes.',
  },
};

let texts = { strings: {}, categories: [], labels: {} };
let catalog = [];
let token = sessionStorageGet('token');
let session = null;

function sessionStorageGet(k) { try { return sessionStorage.getItem(k); } catch { return null; } }
function sessionStorageSet(k, v) { try { v == null ? sessionStorage.removeItem(k) : sessionStorage.setItem(k, v); } catch {} }

// The app's string, with {1}, {2} filled in
function T(name, ...args) {
  let s = (texts.strings[lang] || {})[name] ?? (texts.strings.en || {})[name] ?? OWN[lang][name] ?? OWN.en[name] ?? name;
  args.forEach((a, i) => { s = s.split('{' + (i + 1) + '}').join(String(a)); });
  return s;
}
function P(name, n) {
  const q = lang === 'iw' ? (n === 1 ? 'one' : n === 2 ? 'two' : 'other') : (n === 1 ? 'one' : 'other');
  return T(name + '#' + q, n) !== name + '#' + q ? T(name + '#' + q, n) : T(name + '#other', n);
}

// Builds an element; strings become text, never markup
function h(tag, attrs, ...children) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v == null || v === false) continue;
    if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else if (k === 'class') el.className = v;
    else if (v === true) el.setAttribute(k, '');
    else el.setAttribute(k, v);
  }
  for (const c of children.flat()) {
    if (c == null || c === false) continue;
    el.append(c instanceof Node ? c : document.createTextNode(String(c)));
  }
  return el;
}

function toast(message) {
  const t = $('#toast');
  t.textContent = message;
  t.classList.add('show');
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => t.classList.remove('show'), 3200);
}

async function api(method, path, body) {
  const headers = {};
  if (token) headers.Authorization = 'Bearer ' + token;
  if (body !== undefined && typeof body !== 'string') headers['Content-Type'] = 'application/json';
  const res = await fetch(path, {
    method, headers,
    body: body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body),
  });
  const type = res.headers.get('Content-Type') || '';
  const data = type.includes('json') ? await res.json() : await res.blob();
  if (!res.ok) {
    const err = new Error((data && data.error) || res.statusText);
    err.status = res.status;
    err.code = data && data.error;
    throw err;
  }
  return data;
}

// Turns an engine refusal into the app's own explanation
function explain(err, profile) {
  if (err.code === 'not_allowed') {
    const rule = profile && profile.endRule;
    return T(rule === 'ProfilePassword' ? 'profile_end_needs_password'
      : rule === 'NobodyUntilTimeEnds' ? 'profile_end_needs_time' : 'profile_end_needs_admin');
  }
  if (err.code === 'forbidden') return T('permission_denied') !== 'permission_denied' ? T('permission_denied') : '✕';
  if (err.status === 401 && session && !session.admin) return T('session_ended');
  return err.message;
}

async function run(fn, after) {
  try {
    await fn();
    if (after) await after();
  } catch (err) {
    toast(explain(err, run.profile));
    if (err.status === 401) { setToken(null); boot(); }
  }
}

function setToken(t) { token = t; sessionStorageSet('token', t); }

// Navigation: a stack of screens, so "back" returns to where you were
const stack = [];
function show(screen, push = true) {
  if (push) stack.push(screen);
  $('#back').hidden = stack.length < 2;
  clearInterval(show.timer);
  main.replaceChildren();
  screen();
  window.scrollTo(0, 0);
}
$('#back').addEventListener('click', () => { stack.pop(); show(stack[stack.length - 1], false); });
$('#logout').addEventListener('click', () => run(async () => {
  await api('POST', '/api/logout');
  setToken(null);
  stack.length = 0;
  boot();
}));
function setTitle(text) { $('#title').textContent = text; document.title = text; }

// Dialogs

function dialog(title, build, actions) {
  const d = $('#dialog');
  const form = $('#dialog-form');
  form.replaceChildren(h('h2', {}, title), ...[].concat(build()),
    h('div', { class: 'buttons' }, ...actions.map(([label, fn, cls]) =>
      h('button', { type: 'button', class: cls || '', onclick: async () => { if (await fn() !== false) d.close(); } }, label)),
      h('button', { type: 'button', class: 'secondary', onclick: () => d.close() }, T('cancel'))));
  d.showModal();
}

// How long and what happens after - for turning a profile on and for its shortcut
function activationDialog(title, confirmText, withLabel, onConfirm) {
  const choices = [0, 15, 30, 45, 60, 90, 120, 180];
  let minutes = 0;
  let action = 'NoProfile';
  const custom = h('input', { type: 'number', min: 1, max: 1440, placeholder: T('minutes') });
  const label = h('input', { type: 'text' });
  const actionBox = h('div', { hidden: true });
  const radios = choices.map((m) => h('label', { class: 'row clickable' },
    h('input', { type: 'radio', name: 'min', checked: m === 0, onchange: () => { minutes = m; custom.value = ''; actionBox.hidden = m === 0; } }),
    m === 0 ? T('until_ended') : P('minutes_n', m)));
  custom.addEventListener('input', () => {
    minutes = parseInt(custom.value, 10) || 0;
    radios.forEach((r) => { r.querySelector('input').checked = false; });
    actionBox.hidden = minutes === 0;
  });
  actionBox.append(h('h3', {}, T('when_time_ends')),
    ...[['NoProfile', 'end_action_lift'], ['LockScreen', 'end_action_lock']].map(([v, text]) =>
      h('label', { class: 'row clickable' },
        h('input', { type: 'radio', name: 'act', checked: v === action, onchange: () => { action = v; } }), T(text))));
  dialog(title, () => [
    h('h3', {}, T('for_how_long')), ...radios, h('label', { class: 'field' }, custom), actionBox,
    withLabel ? h('label', { class: 'field' }, h('span', {}, T('label')), label) : null,
  ], [[confirmText, () => onConfirm(minutes, action, label.value)]]);
}

// Screens

async function boot() {
  try {
    [texts, catalog] = await Promise.all([api('GET', '/api/texts'), api('GET', '/api/catalog')]);
  } catch (err) {
    main.replaceChildren(h('p', { class: 'error' }, err.message));
    return;
  }
  const status = await api('GET', '/api/status');
  session = status.signedIn ? status : null;
  if (!session) setToken(null);
  $('#logout').hidden = !session;
  $('#logout').textContent = T('logout');
  stack.length = 0;
  if (!status.adminPasswordSet) show(setupScreen);
  else if (!session) show(loginScreen);
  else if (session.admin && params.get('device')) { show(devicesScreen); show(() => deviceScreen(params.get('device'))); }
  else if (session.admin) show(devicesScreen);
  else show(() => deviceScreen(session.device));
}

function setupScreen() {
  setTitle(T('setup_title'));
  const pw = h('input', { type: 'password', autocomplete: 'new-password' });
  const again = h('input', { type: 'password', autocomplete: 'new-password' });
  main.append(h('div', { class: 'card' },
    h('p', {}, T('setup_desc')),
    h('label', { class: 'field' }, h('span', {}, T('admin_password')), pw),
    h('label', { class: 'field' }, h('span', {}, T('confirm_password')), again),
    h('p', { class: 'muted' }, T('minimum_length_4')),
    h('button', { onclick: () => run(async () => {
      if (pw.value.length < 4 || pw.value !== again.value) { toast(T('minimum_length_4')); return; }
      const r = await api('POST', '/api/setup', { password: pw.value });
      setToken(r.token);
    }, boot) }, T('set'))));
}

async function loginScreen() {
  setTitle('lesser.evil');
  const device = params.get('device');
  const pw = h('input', { type: 'password', autocomplete: 'current-password' });
  const submit = () => run(async () => {
    try {
      const r = await api('POST', '/api/login', { password: pw.value, device: device || '' });
      setToken(r.token);
    } catch (err) {
      if (err.status === 401) { toast(T('wrong_password')); return; }
      if (err.status === 429) { toast(T('try_later')); return; }
      throw err;
    }
  }, boot);
  pw.addEventListener('keydown', (e) => { if (e.key === 'Enter') submit(); });
  const card = h('div', { class: 'card' },
    h('label', { class: 'field' }, h('span', {}, T('password')), pw),
    h('div', { class: 'buttons' }, h('button', { onclick: submit }, T('unlock'))));
  main.append(card);
  if (!device) return;
  // The device's own icon: who is holding it may enter as its profile without a password
  let info;
  try { info = await api('GET', '/api/devices/' + encodeURIComponent(device) + '/public'); } catch { return; }
  setTitle(info.name);
  const active = info.profiles.find((p) => p.id === info.active);
  if (active) main.prepend(h('div', { class: 'card active' }, h('div', { class: 'muted' }, T('active_profile')), h('div', { class: 'big' }, active.name)));
  if (active && active.hasPassword) return;
  const enter = (profile) => run(async () => {
    try {
      const r = await api('POST', '/api/login/free', { device, profile });
      setToken(r.token);
    } catch (err) {
      if (err.code === 'password_needed') { toast(T('profile_on_enter_its_password')); return; }
      throw err;
    }
  }, boot);
  card.querySelector('.buttons').append(h('button', { class: 'secondary', onclick: () => {
    if (active) { enter(active.id); return; }
    dialog(T('choose_profile'), () => [h('p', { class: 'muted' }, T('choose_profile_desc')),
      ...info.profiles.map((p) => h('div', { class: 'row clickable', onclick: () => { $('#dialog').close(); enter(p.id); } },
        h('span', { class: 'grow big' }, p.name), p.hasPassword ? '🔒' : null))], []);
  } }, T('enter_as_user')));
}

async function devicesScreen() {
  setTitle(T('devices'));
  const [devices, status] = await Promise.all([api('GET', '/api/devices'), api('GET', '/api/status')]);
  // Setting up the server, until a device is enrolled
  const setup = h('details', { class: 'card', open: !status.pushCertificate || !devices || devices.length === 0 },
    h('summary', { class: 'big' }, T('setup_steps')),
    h('h3', {}, T('push_cert'), status.pushCertificate ? h('span', { class: 'badge' }, '✓ ' + T('push_cert_ok')) : null),
    h('p', { class: 'muted' }, T('push_cert_desc')),
    (() => {
      const area = h('textarea', { spellcheck: 'false', placeholder: '-----BEGIN CERTIFICATE-----\n…\n-----BEGIN RSA PRIVATE KEY-----\n…' });
      return h('div', {}, area, h('div', { class: 'buttons' }, h('button', { onclick: () => run(async () => {
        await api('PUT', '/api/pushcert', area.value);
        toast(T('push_cert_ok'));
      }, () => show(devicesScreen, false)) }, T('upload'))));
    })(),
    h('h3', {}, T('enroll_profile')),
    h('p', { class: 'muted' }, T('enroll_desc')),
    h('div', { class: 'buttons' }, h('button', { disabled: !status.pushCertificate, onclick: () => run(async () => {
      const blob = await api('GET', '/api/enroll');
      const a = h('a', { href: URL.createObjectURL(blob), download: 'lesser-evil-enroll.mobileconfig' });
      document.body.append(a); a.click(); a.remove();
    }) }, T('download'))),
    h('p', { class: 'muted' }, T('guide')),
    h('h3', {}, T('change_admin_password')),
    (() => {
      const pw = h('input', { type: 'password', autocomplete: 'new-password' });
      return h('div', {}, h('label', { class: 'field' }, pw), h('button', { class: 'secondary', onclick: () => run(async () => {
        if (pw.value.length < 4) { toast(T('minimum_length_4')); return; }
        await api('PUT', '/api/password', { password: pw.value });
        pw.value = '';
        toast(T('saved'));
      }) }, T('change')));
    })());
  main.append(setup);
  if (!devices || devices.length === 0) { main.append(h('p', { class: 'muted' }, T('no_devices'))); return; }
  for (const d of devices) {
    const active = d.active && d.profiles.find((p) => p.id === d.active.id);
    main.append(h('div', { class: 'card clickable' + (active ? ' active' : ''), onclick: () => show(() => deviceScreen(d.udid)) },
      h('div', { class: 'big' }, d.name),
      h('div', { class: 'muted' }, [d.model, d.osVersion && 'iOS ' + d.osVersion].filter(Boolean).join(' · ')),
      h('div', {}, T('active_profile') + ': ' + (active ? active.name : T('no_profile'))),
      !d.enrolled ? h('div', { class: 'error' }, T('not_enrolled')) : null,
      d.supervised === false ? h('span', { class: 'badge warn' }, '⚠ ' + T('not_supervised').split(':')[0]) : null));
  }
}

function fmtLeft(ms) {
  const total = Math.max(0, Math.ceil(ms / 1000));
  const hh = Math.floor(total / 3600), mm = Math.floor((total % 3600) / 60), ss = total % 60;
  const pad = (n) => String(n).padStart(2, '0');
  return hh > 0 ? `${hh}:${pad(mm)}:${pad(ss)}` : `${mm}:${pad(ss)}`;
}
const fmtMinute = (m) => String(Math.floor(m / 60)).padStart(2, '0') + ':' + String(m % 60).padStart(2, '0');
function dayNames() {
  const f = new Intl.DateTimeFormat(lang === 'iw' ? 'he' : 'en', { weekday: 'short' });
  return [...Array(7)].map((_, i) => f.format(new Date(Date.UTC(2026, 10, 1 + i, 12)))); // 1 Nov 2026 is a Sunday
}
function daysText(days) {
  if (days === 127) return T('every_day');
  const names = dayNames();
  return names.filter((_, i) => (days >> i) & 1).join(', ');
}

async function deviceScreen(udid) {
  const d = await api('GET', '/api/devices/' + encodeURIComponent(udid));
  const admin = session.admin;
  setTitle(d.name);
  const reload = () => show(() => deviceScreen(udid), false);
  const active = d.active && d.profiles.find((p) => p.id === d.active.id);
  run.profile = active;
  const skew = Date.now() - new Date(d.now).getTime();

  if (!admin && d.session && !d.session.current) {
    main.append(h('div', { class: 'warn' }, T('session_ended')));
    setToken(null);
    return;
  }
  if (d.supervised === false) main.append(h('div', { class: 'warn' }, T('not_supervised')));
  if (admin && d.lastError) main.append(h('div', { class: 'warn' }, T('last_error') + ': ', h('span', { class: 'ltr' }, d.lastError)));

  // The active profile, as on the Android home screen
  const left = h('div', { class: 'big' });
  const card = h('div', { class: 'card' + (active ? ' active' : '') },
    h('div', { class: 'muted' }, T('active_profile')));
  if (admin) {
    const select = h('select', { onchange: () => {
      const id = select.value === '' ? null : parseInt(select.value, 10);
      select.value = active ? String(active.id) : '';
      if (id === null) { run(() => api('POST', `/api/devices/${udid}/end`), reload); return; }
      const p = d.profiles.find((x) => x.id === id);
      activationDialog(p.name, T('activate'), false, (minutes, endAction) => run(() =>
        api('POST', `/api/devices/${udid}/activate`, { profile: id, minutes, endAction }), reload));
    } }, h('option', { value: '' }, T('no_profile_general')),
    ...d.profiles.map((p) => h('option', { value: p.id, selected: active && p.id === active.id }, p.name)));
    card.append(select);
  } else {
    card.append(h('div', { class: 'big' }, active ? active.name : T('no_profile')));
  }
  if (d.active && d.active.deadline) {
    card.append(left);
    const tick = () => { left.textContent = T('time_left', fmtLeft(new Date(d.active.deadline).getTime() - (Date.now() - skew))); };
    tick();
    show.timer = setInterval(tick, 1000);
  }
  if (active) {
    card.append(h('div', { class: 'buttons' },
      d.active.deadline ? h('button', { class: 'secondary', disabled: !d.canAddTime, onclick: () => dialog(active.name, () =>
        [h('p', { class: 'muted' }, d.canAddTime ? '' : T('add_time_not_allowed')),
          h('div', { class: 'buttons' }, ...[5, 15, 30, 60].map((m) => h('button', { type: 'button', onclick: () => {
            $('#dialog').close(); run(() => api('POST', `/api/devices/${udid}/addtime`, { minutes: m }), reload);
          } }, '+' + m)))], []) }, T('add_time')) : null,
      h('button', { class: 'danger', onclick: () => run(() => api('POST', `/api/devices/${udid}/end`), reload) }, T('end_profile'))));
  }
  // On an iPhone the admin edits each profile on its own page, so only a child needs the hint
  if (!admin) card.append(h('p', { class: 'muted' }, T('profile_card_child_hint')));
  main.append(card);

  if (!admin) { childView(d, udid, reload); return; }

  // Admin: tabs
  const tabs = [['profiles', T('profiles')], ['general', T('general_restrictions')], ['shortcuts', T('shortcut')], ['device', T('device_tab')]];
  let tab = deviceScreen.tab || 'profiles';
  const body = h('div');
  const bar = h('div', { class: 'tabs' }, ...tabs.map(([id, text]) => h('button', { class: id === tab ? 'on' : '', onclick: () => { deviceScreen.tab = id; reload(); } }, text)));
  main.append(bar, body);
  if (tab === 'profiles') profilesTab(d, udid, body, reload);
  if (tab === 'general') generalTab(d, udid, body, reload);
  if (tab === 'shortcuts') shortcutsTab(d, udid, body, reload);
  if (tab === 'device') deviceTab(d, udid, body, reload);
}

function profilesTab(d, udid, body, reload) {
  body.append(h('p', { class: 'muted' }, T('profiles_intro')));
  for (const p of d.profiles) {
    const isActive = d.active && d.active.id === p.id;
    body.append(h('div', { class: 'card clickable' + (isActive ? ' active' : ''), onclick: () => show(() => profileScreen(udid, p.id)) },
      h('div', { class: 'big' }, p.name),
      h('div', { class: 'muted' }, [isActive && T('active_now'), p.hasPassword && T('has_password'), p.schedule && p.schedule.length && T('has_schedule')].filter(Boolean).join(' · '))));
  }
  body.append(h('div', { class: 'buttons' }, h('button', { onclick: () => {
    const name = h('input', { type: 'text' });
    let template = 'Empty', copyOf = null;
    const options = [['YoungChild'], ['Teen'], ['Guest'], ['Empty']].map(([t]) => h('label', { class: 'row clickable' },
      h('input', { type: 'radio', name: 'tpl', checked: t === 'Empty', onchange: () => { template = t; copyOf = null; } }),
      h('span', { class: 'grow' }, h('div', {}, T('template_' + t.replace(/([A-Z])/g, (m, c, i) => (i ? '_' : '') + c.toLowerCase()))),
        h('div', { class: 'muted' }, T('template_' + t.replace(/([A-Z])/g, (m, c, i) => (i ? '_' : '') + c.toLowerCase()) + '_desc')))));
    const copies = d.profiles.map((p) => h('label', { class: 'row clickable' },
      h('input', { type: 'radio', name: 'tpl', onchange: () => { copyOf = p.id; } }), T('copy_of_profile', p.name)));
    dialog(T('new_profile'), () => [h('label', { class: 'field' }, h('span', {}, T('profile_name')), name), h('h3', {}, T('start_from')), ...options, ...copies],
      [[T('create'), async () => {
        if (!name.value.trim()) return false;
        await run(async () => {
          const r = await api('POST', `/api/devices/${udid}/profiles`, { name: name.value, template, copyOf });
          show(() => profileScreen(udid, r.id));
        });
      }]]);
  } }, '+ ' + T('new_profile'))));
}

// The restriction list, grouped as in the Android app. isOn(kind, key) says whether a
// restriction is set; toggle(kind, key, on) changes it; locked(kind, key, on) greys one out;
// extra(kind, key) adds controls to a set restriction.
function restrictionList(container, d, isOn, toggle, locked, extra) {
  const groups = [['device', T('device_states')], ...texts.categories.map((c) => [c.id, T(c.title)])];
  for (const [id, title] of groups) {
    const entries = catalog.filter((c) => c.category === id);
    if (!entries.length) continue;
    const list = h('div', { class: 'card list' });
    for (const c of entries) {
      const on = isOn(c.kind, c.key);
      const unsupported = c.support === 'unsupported';
      const isLocked = unsupported || (locked && locked(c.kind, c.key, on));
      const box = h('input', { type: 'checkbox', checked: on, disabled: isLocked,
        onchange: () => toggle(c.kind, c.key, box.checked) });
      const notes = [];
      if (c.support === 'inherent') notes.push(h('span', { class: 'badge' }, T('inherent')));
      if (unsupported) notes.push(h('span', { class: 'badge' }, T('unsupported')));
      if (c.supervision) notes.push(h('span', { class: d.supervised === false ? 'badge warn' : 'badge' }, T('supervision')));
      list.append(h('label', { class: 'row clickable' + (unsupported ? ' off' : '') }, box,
        h('span', { class: 'grow' }, h('div', {}, T(c.label)), ...notes,
          c.reason || c.note ? h('div', { class: 'muted' }, lang === 'iw' ? (c.reasonIw || c.noteIw) : (c.reason || c.note)) : null,
          on && extra ? extra(c.kind, c.key) : null)));
    }
    container.append(h('h3', {}, title), list);
  }
}

// The device's apps, to hide and block
function appList(container, d, isOn, toggle, locked, extra) {
  const search = h('input', { type: 'text', placeholder: T('search_apps') });
  const list = h('div', { class: 'card list' });
  const known = new Map((d.apps || []).map((a) => [a.id, a.name]));
  const render = () => {
    list.replaceChildren();
    const q = search.value.trim().toLowerCase();
    const ids = new Set([...(d.apps || []).map((a) => a.id)]);
    const blocked = [];
    for (const kind of ['Hidden', 'Suspended']) for (const id of ids) if (isOn(kind, id)) blocked.push(id);
    const all = [...new Set([...blocked, ...ids])];
    let shown = 0;
    for (const id of all) {
      const name = known.get(id) || id;
      const on = isOn('Hidden', id) || isOn('Suspended', id);
      if (q && !name.toLowerCase().includes(q) && !id.toLowerCase().includes(q)) continue;
      if (!q && !on && shown > 60) continue;
      shown++;
      const box = h('input', { type: 'checkbox', checked: on, disabled: locked && locked('Hidden', id, on),
        onchange: () => toggle('Hidden', id, box.checked) });
      list.append(h('label', { class: 'row clickable' }, box,
        h('span', { class: 'grow' }, h('div', {}, name), h('div', { class: 'muted ltr' }, id), on && extra ? extra('Hidden', id) : null)));
    }
    if (!list.children.length) list.append(h('p', { class: 'muted' }, (d.apps || []).length ? '—' : T('no_apps')));
  };
  search.addEventListener('input', render);
  render();
  container.append(h('h3', {}, T('apps'), h('span', { class: 'badge' }, T('hide_app'))), search, list);
}

async function profileScreen(udid, id) {
  const d = await api('GET', '/api/devices/' + encodeURIComponent(udid));
  const p = d.profiles.find((x) => x.id === id);
  if (!p) { stack.pop(); show(stack[stack.length - 1], false); return; }
  const admin = session.admin;
  setTitle(p.name);
  const reload = () => show(() => profileScreen(udid, id), false);
  const isActive = d.active && d.active.id === id;
  const has = (kind, key) => p.blocks.some((b) => b.kind === kind && b.key === key);
  const block = (kind, key) => p.blocks.find((b) => b.kind === kind && b.key === key);

  const head = h('div', { class: 'card' + (isActive ? ' active' : '') },
    h('div', { class: 'row' }, h('span', { class: 'grow big' }, p.name),
      admin ? h('button', { class: 'link', onclick: () => {
        const name = h('input', { type: 'text', value: p.name });
        dialog(T('profile_name'), () => [name], [[T('save'), () => run(() => api('PATCH', `/api/devices/${udid}/profiles/${id}`, { name: name.value }), reload)]]);
      } }, '✎') : null),
    h('p', { class: 'muted' }, T(isActive ? 'profile_is_active' : 'profile_is_not_active')));
  if (admin && !isActive) head.append(h('button', { onclick: () => activationDialog(p.name, T('activate'), false, (minutes, endAction) =>
    run(() => api('POST', `/api/devices/${udid}/activate`, { profile: id, minutes, endAction }), reload)) }, T('activate_now')));
  main.append(head);

  // Password
  main.append(h('h2', {}, T('password')), h('div', { class: 'card' },
    h('p', { class: 'muted' }, T(p.hasPassword ? 'profile_has_password' : 'profile_no_password')),
    h('div', { class: 'buttons' },
      h('button', { class: 'secondary', onclick: () => {
        const a = h('input', { type: 'password', autocomplete: 'new-password' });
        const b = h('input', { type: 'password', autocomplete: 'new-password' });
        dialog(T('profile_password'), () => [h('label', { class: 'field' }, h('span', {}, T('password')), a),
          h('label', { class: 'field' }, h('span', {}, T('confirm_password')), b), h('p', { class: 'muted' }, T('minimum_length_4'))],
        [[T('set'), async () => {
          if (a.value.length < 4 || a.value !== b.value) { toast(T('minimum_length_4')); return false; }
          await run(() => api('PATCH', `/api/devices/${udid}/profiles/${id}`, { password: a.value }), reload);
        }]]);
      } }, T(p.hasPassword ? 'change' : 'set')),
      p.hasPassword ? h('button', { class: 'danger', onclick: () => run(() => api('PATCH', `/api/devices/${udid}/profiles/${id}`, { password: '' }), reload) }, T('remove')) : null)));

  // Who can end it
  main.append(h('h2', {}, T('who_can_end')), h('div', { class: 'card list' },
    ...['AdminOnly', 'ProfilePassword', 'Anyone', 'NobodyUntilTimeEnds'].map((rule) => {
      const key = { AdminOnly: 'admin', ProfilePassword: 'password', Anyone: 'anyone', NobodyUntilTimeEnds: 'strict' }[rule];
      return h('label', { class: 'row clickable' + (!admin && p.endRule !== rule ? ' off' : '') },
        h('input', { type: 'radio', name: 'rule', checked: p.endRule === rule, disabled: !admin,
          onchange: () => run(() => api('PATCH', `/api/devices/${udid}/profiles/${id}`, { endRule: rule }), reload) }),
        h('span', { class: 'grow' }, h('div', {}, T('end_rule_' + key)), h('div', { class: 'muted' }, T('end_rule_' + key + '_desc'))));
    })));

  // Schedule
  const schedule = h('div', { class: 'card list' });
  (p.schedule || []).forEach((w, i) => schedule.append(h('div', { class: 'row' },
    h('span', { class: 'grow' }, h('div', { class: 'ltr' }, fmtMinute(w.start) + ' – ' + fmtMinute(w.end)), h('div', { class: 'muted' }, daysText(w.days))),
    admin ? h('button', { class: 'link', onclick: () => run(() => api('DELETE', `/api/devices/${udid}/profiles/${id}/schedule/${i}`), reload) }, T('delete')) : null)));
  schedule.append(h('button', { class: 'secondary', onclick: () => {
    let days = 127;
    const names = dayNames();
    const dayButtons = names.map((n, i) => {
      const b = h('button', { type: 'button', class: 'on', onclick: () => { days ^= 1 << i; b.classList.toggle('on', (days >> i) & 1); } }, n);
      return b;
    });
    const from = h('input', { type: 'time', value: '08:00' });
    const until = h('input', { type: 'time', value: '13:00' });
    const minutesOf = (v) => { const [hh, mm] = v.split(':').map(Number); return hh * 60 + mm; };
    dialog(T('add_time_window'), () => [h('h3', {}, T('on_which_days')), h('div', { class: 'days' }, ...dayButtons),
      h('label', { class: 'field' }, h('span', {}, T('from_time')), from), h('label', { class: 'field' }, h('span', {}, T('until_time')), until)],
    [[T('confirm'), async () => {
      if (!days || !from.value || !until.value) return false;
      await run(() => api('POST', `/api/devices/${udid}/profiles/${id}/schedule`, { days, start: minutesOf(from.value), end: minutesOf(until.value) }), reload);
    }]]);
  } }, '+ ' + T('add_time_window')));
  main.append(h('h2', {}, T('schedule')), h('p', { class: 'muted' }, T('schedule_desc')), schedule);

  // Restrictions
  const setBlock = (kind, key, on) => run(() => api('PUT', `/api/devices/${udid}/profiles/${id}/blocks`, { kind, key, blocked: on }), reload);
  // A profile may add to itself and lift only what it may; the admin decides which those are
  const locked = admin ? null : (kind, key, on) => on && !(block(kind, key) || {}).liftable;
  const liftable = admin ? (kind, key) => {
    const b = block(kind, key);
    const box = h('input', { type: 'checkbox', checked: b && b.liftable,
      onchange: () => run(() => api('PUT', `/api/devices/${udid}/profiles/${id}/liftable`, { kind, key, liftable: box.checked }), reload) });
    return h('label', { class: 'row', onclick: (e) => e.stopPropagation() }, box, h('span', { class: 'muted' }, T('may_lift')));
  } : null;
  main.append(h('h2', {}, T('profile_restrictions')), h('p', { class: 'muted' }, admin ? T('profile_restrictions_desc') : T('profile_card_child_hint')));
  restrictionList(main, d, has, setBlock, locked, liftable);
  appList(main, d, has, setBlock, locked, liftable);

  if (admin) main.append(h('div', { class: 'buttons' },
    h('button', { class: 'secondary', onclick: () => run(async () => {
      const r = await api('POST', `/api/devices/${udid}/profiles`, { name: T('copy_of_profile', p.name), copyOf: id });
      show(() => profileScreen(udid, r.id));
    }) }, T('duplicate')),
    h('button', { class: 'danger', onclick: () => dialog(p.name, () => [h('p', {}, T('delete_profile_confirm'))],
      [[T('delete'), () => run(async () => { await api('DELETE', `/api/devices/${udid}/profiles/${id}`); stack.pop(); show(stack[stack.length - 1], false); }), 'danger']]) }, T('delete'))));
}

function generalTab(d, udid, body, reload) {
  body.append(h('p', { class: 'muted' }, T('general_restrictions_desc') + ' ' + T('general_blocks_desc')));
  if (d.profiles.some((p) => !p.hasPassword)) body.append(h('p', { class: 'muted' }, T('general_blocks_password_hint')));
  const find = (kind, key) => (d.general || []).find((g) => g.kind === kind && g.key === key);
  const isOn = (kind, key) => !!find(kind, key);
  const toggle = (kind, key, on) => run(() => api('PUT', `/api/devices/${udid}/general`, { kind, key, blocked: on }), reload);
  const allowed = (kind, key) => {
    const g = find(kind, key);
    if (!d.profiles.length) return null;
    return h('div', { onclick: (e) => e.stopPropagation() }, h('div', { class: 'muted' }, T('may_lift_title')),
      h('div', { class: 'chips' }, ...d.profiles.map((p) => {
        const box = h('input', { type: 'checkbox', checked: (g.allowed || []).includes(p.id),
          onchange: () => run(() => api('PUT', `/api/devices/${udid}/general/allowed`, { kind, key, profile: p.id, allowed: box.checked }), reload) });
        return h('label', {}, box, p.name);
      })));
  };
  restrictionList(body, d, isOn, toggle, null, allowed);
  appList(body, d, isOn, toggle, null, allowed);
}

function shortcutsTab(d, udid, body, reload) {
  body.append(h('p', { class: 'muted' }, T('shortcuts_desc')));
  const list = h('div', { class: 'card list' });
  for (const s of d.shortcuts || []) {
    const p = d.profiles.find((x) => x.id === s.profileId);
    list.append(h('div', { class: 'row' }, h('span', { class: 'grow' }, h('div', {}, s.label),
      h('div', { class: 'muted' }, (p ? p.name : '') + (s.minutes ? ' · ' + P('minutes_n', s.minutes) + ' · ' + T(s.endAction === 'LockScreen' ? 'end_action_lock' : 'end_action_lift') : ''))),
      h('button', { class: 'link', onclick: () => run(() => api('DELETE', `/api/devices/${udid}/shortcuts/${s.token}`), reload) }, T('delete'))));
  }
  if (list.children.length) body.append(list);
  body.append(h('div', { class: 'buttons' }, ...d.profiles.map((p) => h('button', { class: 'secondary', onclick: () =>
    activationDialog(p.name, T('create_shortcut'), true, (minutes, endAction, label) =>
      run(() => api('POST', `/api/devices/${udid}/shortcuts`, { profile: p.id, minutes, endAction, label }), reload)) }, '+ ' + p.name))));
}

function deviceTab(d, udid, body, reload) {
  const name = h('input', { type: 'text', value: d.name });
  const zone = h('input', { type: 'text', value: d.timeZone || Intl.DateTimeFormat().resolvedOptions().timeZone, class: 'ltr' });
  body.append(h('div', { class: 'card' },
    h('label', { class: 'field' }, h('span', {}, T('device_name')), name),
    h('label', { class: 'field' }, h('span', {}, T('time_zone')), zone),
    h('button', { onclick: () => run(() => api('PATCH', `/api/devices/${udid}`, { name: name.value, timeZone: zone.value }), () => { toast(T('saved')); reload(); }) }, T('save'))),
  h('div', { class: 'card' },
    h('p', { class: 'muted ltr' }, [d.model, d.osVersion && 'iOS ' + d.osVersion, d.udid].filter(Boolean).join(' · ')),
    h('p', { class: 'muted' }, T('last_seen') + ': ' + new Date(d.lastSeen).toLocaleString(lang === 'iw' ? 'he' : 'en')),
    d.supervised ? h('span', { class: 'badge' }, '✓ ' + T('supervised')) : null,
    h('div', { class: 'buttons' },
      h('button', { class: 'secondary', onclick: () => run(() => api('POST', `/api/devices/${udid}/refresh`), () => toast(T('saved'))) }, T('refresh')),
      h('button', { class: 'secondary', onclick: () => run(() => api('POST', `/api/devices/${udid}/resend`), () => toast(T('saved'))) }, T('resend')),
      !d.enrolled ? h('button', { class: 'danger', onclick: () => run(async () => { await api('DELETE', `/api/devices/${udid}`); stack.pop(); show(stack[stack.length - 1], false); }) }, T('remove_device')) : null)));
}

// A profile's own session: its profile, and the general restrictions it may lift
function childView(d, udid, reload) {
  const me = d.profiles.find((p) => p.id === d.session.profile);
  if (!me) return;
  main.append(h('div', { class: 'buttons' }, h('button', { onclick: () => show(() => profileScreen(udid, me.id)) }, T('my_profile'))));
  const mine = (d.general || []).filter((g) => (g.allowed || []).includes(me.id));
  if (!mine.length) return;
  const lifted = (g) => (d.active.lifted || []).some((b) => b.kind === g.kind && b.key === g.key);
  const list = h('div', { class: 'card list' });
  for (const g of mine) {
    const entry = catalog.find((c) => c.kind === g.kind && c.key === g.key);
    const label = entry && entry.label ? T(entry.label) : ((d.apps || []).find((a) => a.id === g.key) || { name: g.key }).name;
    const box = h('input', { type: 'checkbox', checked: lifted(g),
      onchange: () => run(() => api('PUT', `/api/devices/${udid}/lift`, { kind: g.kind, key: g.key, lifted: box.checked }), reload) });
    list.append(h('label', { class: 'row clickable' }, box, h('span', { class: 'grow' }, label), lifted(g) ? h('span', { class: 'badge' }, T('lifted')) : null));
  }
  main.append(h('h2', {}, T('allowed_to_lift')), h('p', { class: 'muted' }, T('lift_now')), list);
}

boot();
