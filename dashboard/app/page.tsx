'use client';
import { FormEvent, useCallback, useEffect, useRef, useState } from 'react';

const API = process.env.NEXT_PUBLIC_API ?? '';
type Role = 'ADMIN' | 'OPERATOR' | 'VIEWER';
type Auth = { token: string; role: Role; username: string; sid: string };
type Device = { id: number; name: string; online: boolean; allowedCommands: string; lastStats?: string };
type Cmd = { id: number; deviceId: number; name: string; status: string; output?: string; requestedBy?: string };
type Ev = { id: number; deviceId: number; severity: string; message: string; createdAt: string };
type User = { id: number; username: string; role: Role };
type Def = { id: number; deviceId: number; name: string; description: string; expectedOutput: string; viewerVisible: boolean; operatorCanRun: boolean; script?: string | null };

const STEPS = ['Queued', 'Delivered', 'Running', 'Result'];
const stepOf = (s: string) => (s === 'SUCCESS' || s === 'FAILED' ? 3 : ['QUEUED', 'DELIVERED', 'RUNNING'].indexOf(s));
const upsert = <T extends { id: number }>(l: T[], x: T, max = 50) => [x, ...l.filter((i) => i.id !== x.id)].sort((a, b) => b.id - a.id).slice(0, max);
const errText = (t: string) => { try { return JSON.parse(t).message || t; } catch { return t; } };
const statsLine = (d: Device) => { try { const s = JSON.parse(d.lastStats || '{}'); return s.host ? `${s.host}, load ${s.load}, ${s.freeDiskGb} GB free` : 'Online'; } catch { return 'Online'; } };

function Rail({ status }: { status: string }) {
  const at = stepOf(status);
  return (
    <div className="rail" aria-label={`Status: ${status}`}>
      {STEPS.map((label, n) => {
        const final = n === 3 && at === 3;
        const cls = final ? (status === 'FAILED' ? 'bad' : 'ok') : n <= at ? 'done' : '';
        return <span key={label} className={cls}>{final ? (status === 'FAILED' ? 'Failed' : 'Succeeded') : label}</span>;
      })}
    </div>
  );
}

function Login({ onAuth, notice }: { onAuth: (a: Auth) => void; notice: string }) {
  const [err, setErr] = useState('');
  const submit = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    setErr('');
    const f = new FormData(e.currentTarget);
    try {
      const r = await fetch(`${API}/api/auth/login`, { method: 'POST', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ username: f.get('u'), password: f.get('p') }) });
      if (!r.ok) return setErr(errText(await r.text()) || (r.status === 401 ? 'Wrong username or password' : `Sign in failed (${r.status})`));
      onAuth(await r.json());
    } catch { setErr('Cannot reach the server. Check your connection and try again.'); }
  };
  return (
    <form className="login" onSubmit={submit}>
      <h1>Command and Alert Hub</h1>
      {notice && <div className="notice" role="status">{notice}</div>}
      <input name="u" placeholder="Username" autoComplete="username" required />
      <input name="p" type="password" placeholder="Password" autoComplete="current-password" required />
      {err && <div className="err" role="alert">{err}</div>}
      <button className="solid">Sign in</button>
    </form>
  );
}

const osOf = (d?: Device) => { try { return /win/i.test(JSON.parse(d?.lastStats || '{}').os || 'Windows') ? 'Windows cmd.exe' : 'Linux bash'; } catch { return 'Windows cmd.exe'; } };

function CommandForm({ init, call, onDone, onCancel, defaultOs }: {
  init: Partial<Def> & { deviceId: number };
  call: (p: string, i?: RequestInit) => Promise<any>;
  onDone: () => void; onCancel: () => void; defaultOs: string;
}) {
  const [f, setF] = useState({ name: init.name ?? '', description: init.description ?? '', script: init.script ?? '', expectedOutput: init.expectedOutput ?? '', viewerVisible: init.viewerVisible ?? true, operatorCanRun: init.operatorCanRun ?? true });
  const [ask, setAsk] = useState('');
  const [os, setOs] = useState(defaultOs);
  const [err, setErr] = useState('');
  const [busy, setBusy] = useState('');
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => { box.current?.scrollIntoView({ behavior: 'smooth', block: 'center' }); }, []);
  const set = (k: string, v: string | boolean) => setF((p) => ({ ...p, [k]: v }));

  const generate = async () => {
    setBusy('generate'); setErr('');
    try {
      const r = await call('/api/catalog/suggest', { method: 'POST', body: JSON.stringify({ description: ask, os }) });
      setF((p) => ({ ...p, name: p.name || r.name, script: r.script, description: r.description, expectedOutput: r.expectedOutput }));
    } catch (e) { setErr((e as Error).message); } finally { setBusy(''); }
  };
  const explain = async () => {
    setBusy('explain'); setErr('');
    try {
      const r = await call('/api/catalog/explain', { method: 'POST', body: JSON.stringify({ script: f.script, os }) });
      setF((p) => ({ ...p, description: r.description, expectedOutput: r.expectedOutput }));
    } catch (e) { setErr((e as Error).message); } finally { setBusy(''); }
  };
  const save = async () => {
    try {
      await call(init.id ? `/api/catalog/${init.id}` : '/api/catalog', { method: init.id ? 'PUT' : 'POST', body: JSON.stringify({ ...f, deviceId: init.deviceId }) });
      onDone();
    } catch (e) { setErr((e as Error).message); }
  };

  return (
    <div className="item form-card" ref={box}>
      <h2>{init.id ? 'Edit command' : 'Add command'}</h2>
      <div className="step"><b>1. Ask the AI for a command</b> <span className="muted">Only used to get the command. It is not saved.</span></div>
      <textarea aria-label="What should the command do" placeholder="e.g. show free disk space on the C drive" value={ask} onChange={(e) => setAsk(e.target.value)} />
      <div className="row">
        <select value={os} onChange={(e) => setOs(e.target.value)} aria-label="Operating system">
          <option>Windows cmd.exe</option><option>Linux bash</option>
        </select>
        <button onClick={generate} disabled={!!busy || !ask.trim()}>{busy === 'generate' ? 'Generating...' : 'Generate with AI'}</button>
      </div>

      <div className="step"><b>2. Review and save</b></div>
      <label>Name<input value={f.name} onChange={(e) => set('name', e.target.value)} /></label>
      <label>Command that runs on the device<textarea className="mono" value={f.script} onChange={(e) => set('script', e.target.value)} /></label>
      <label>Description, shown to users on hover<textarea value={f.description} onChange={(e) => set('description', e.target.value)} /></label>
      <div className="row"><button onClick={explain} disabled={!!busy || !f.script.trim()}>{busy === 'explain' ? 'Writing...' : 'Rewrite description from the command'}</button></div>
      <label>Example of the expected output<textarea className="mono" value={f.expectedOutput} onChange={(e) => set('expectedOutput', e.target.value)} /></label>
      <label className="chk"><input type="checkbox" checked={f.viewerVisible} onChange={(e) => set('viewerVisible', e.target.checked)} /> Viewers can see this command</label>
      <label className="chk"><input type="checkbox" checked={f.operatorCanRun} onChange={(e) => set('operatorCanRun', e.target.checked)} /> Operators can run it</label>
      {err && <div className="err" role="alert">{err}</div>}
      <div className="row" style={{ marginTop: 10 }}><button className="solid" onClick={save}>Save</button><button onClick={onCancel}>Cancel</button></div>
    </div>
  );
}

export default function Page() {
  const [auth, setAuth] = useState<Auth | null>(null);
  const [ready, setReady] = useState(false);
  const [tab, setTab] = useState<'devices' | 'alerts' | 'users'>('devices');
  const [devices, setDevices] = useState<Device[]>([]);
  const [cmds, setCmds] = useState<Cmd[]>([]);
  const [events, setEvents] = useState<Ev[]>([]);
  const [users, setUsers] = useState<User[]>([]);
  const [error, setError] = useState('');
  const [newToken, setNewToken] = useState('');
  const [notice, setNotice] = useState('');
  const [defs, setDefs] = useState<Def[]>([]);
  const [editing, setEditing] = useState<{ deviceId: number; def?: Def } | null>(null);

  useEffect(() => {
    const s = localStorage.getItem('hub-auth');
    if (s) setAuth(JSON.parse(s));
    setReady(true);
    navigator.serviceWorker?.register('/sw.js').catch(() => {});
  }, []);

  const login = (a: Auth) => { localStorage.setItem('hub-auth', JSON.stringify(a)); setNotice(''); setAuth(a); };
  const logout = useCallback((msg?: unknown) => { localStorage.removeItem('hub-auth'); setAuth(null); setNotice(typeof msg === 'string' ? msg : ''); }, []);
  const isAdmin = auth?.role === 'ADMIN';
  const canRun = auth?.role !== 'VIEWER';

  const call = useCallback(async (path: string, init: RequestInit = {}) => {
    const r = await fetch(API + path, { ...init, headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${auth?.token}` } });
    if (r.status === 401) {
      const why = /error_description="([^"]+)"/.exec(r.headers.get('WWW-Authenticate') ?? '')?.[1];
      logout(why ?? 'Your session expired. Please sign in again.');
      throw new Error(why ?? 'Session expired');
    }
    const t = await r.text();
    if (!r.ok) throw new Error(errText(t) || (r.status === 403 ? 'Your role cannot do this' : r.statusText));
    return t ? JSON.parse(t) : null;
  }, [auth, logout]);

  const guard = (p: Promise<unknown>) => p.catch((e) => setError(e.message));

  useEffect(() => {
    if (!auth) return;
    setError('');
    guard(Promise.all([call('/api/devices'), call('/api/commands'), call('/api/events'), call('/api/catalog')]).then(([d, c, e, k]) => { setDevices(d); setCmds(c); setEvents(e); setDefs(k); }));
    if (isAdmin) guard(call('/api/users').then(setUsers));
    const es = new EventSource(`${API}/api/stream?access_token=${encodeURIComponent(auth.token)}`);
    const data = (m: Event) => JSON.parse((m as MessageEvent).data);
    es.addEventListener('logout', (m) => { const ev = data(m); if (ev.username === auth.username && ev.keep !== auth.sid) logout(ev.reason); });
    es.addEventListener('device', (m) => { const d: Device = data(m); setDevices((l) => (l.some((x) => x.id === d.id) ? l.map((x) => (x.id === d.id ? d : x)) : [...l, d])); });
    es.addEventListener('command', (m) => setCmds((l) => upsert(l, data(m) as Cmd, 30)));
    es.addEventListener('event', (m) => setEvents((l) => upsert(l, data(m) as Ev)));
    return () => es.close();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [auth, call, isAdmin]);

  if (!ready) return null;
    if (!auth) return <Login onAuth={login} notice={notice} />;

  const nameOf = (id: number) => devices.find((d) => d.id === id)?.name ?? `Device ${id}`;
  const agentUrl = (API || window.location.origin).replace(/^http/, 'ws') + '/agent';

  const run = (d: Device, name: string) => guard(call(`/api/devices/${d.id}/commands`, { method: 'POST', body: JSON.stringify({ name }) }));
  // const addDevice = (e: FormEvent<HTMLFormElement>) => {
  //   e.preventDefault();
  //   const f = new FormData(e.currentTarget); const form = e.currentTarget;
  //   guard(call('/api/devices', { method: 'POST', body: JSON.stringify({ name: f.get('name'), allowedCommands: f.get('cmds') }) })
  //     .then((r) => { setNewToken(r.token); setDevices((l) => [...l, r.device]); form.reset(); }));
  // };
  const removeDevice = (d: Device) => confirm(`Remove ${d.name}?`) && guard(call(`/api/devices/${d.id}`, { method: 'DELETE' }).then(() => setDevices((l) => l.filter((x) => x.id !== d.id))));
  const addUser = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const f = new FormData(e.currentTarget); const form = e.currentTarget;
    guard(call('/api/users', { method: 'POST', body: JSON.stringify({ username: f.get('username'), password: f.get('password'), role: f.get('role') }) })
      .then((u) => { setUsers((l) => [...l, u]); form.reset(); setError(''); }));
  };
  const removeUser = (u: User) => confirm(`Delete ${u.username}?`) && guard(call(`/api/users/${u.id}`, { method: 'DELETE' }).then(() => setUsers((l) => l.filter((x) => x.id !== u.id))));
    const loadDefs = () => guard(call('/api/catalog').then(setDefs));
  const mayRun = (f: Def) => auth.role === 'ADMIN' || (auth.role === 'OPERATOR' && f.operatorCanRun);
  const removeDef = (f: Def) => confirm(`Delete command ${f.name}?`) && guard(call(`/api/catalog/${f.id}`, { method: 'DELETE' }).then(loadDefs));
  const wake = (d: Device) => guard(call(`/api/devices/${d.id}/wake`, { method: 'POST' }).then(() => alert('Wake signal sent. The PC starts only if Wake-on-LAN is enabled in its BIOS and the hub is on the same network.')));
  const editMac = (d: Device) => { const mac = prompt('MAC address, e.g. AA-BB-CC-DD-EE-FF'); if (mac) guard(call(`/api/devices/${d.id}/mac`, { method: 'PUT', body: JSON.stringify({ mac }) }).then((u) => setDevices((l) => l.map((x) => (x.id === u.id ? u : x))))); };
  const downloadSetup = async (d: Device) => {
    const hubUrl = (API || window.location.origin).replace(/^http/, 'ws') + '/agent';
    const r = await fetch(`${API}/api/devices/${d.id}/setup?url=${encodeURIComponent(hubUrl)}`, { headers: { Authorization: `Bearer ${auth.token}` } });
    if (!r.ok) return setError('Could not create the setup file');
    const a = document.createElement('a');
    a.href = URL.createObjectURL(await r.blob());
    a.download = 'agent.properties';
    a.click();
  };
  const addDevice = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const f = new FormData(e.currentTarget); const form = e.currentTarget;
    guard(call('/api/devices', { method: 'POST', body: JSON.stringify({ name: f.get('name'), mac: f.get('mac') }) })
      .then((r) => { setDevices((l) => [...l, r.device]); downloadSetup(r.device); form.reset(); }));
  };
  const clearHistory = () => confirm('Delete all command history and alerts?') && guard(call('/api/history', { method: 'DELETE' }).then(() => { setCmds([]); setEvents([]); }));

  const tabs: ['devices' | 'alerts' | 'users', string][] = [['devices', 'Devices'], ['alerts', 'Alerts'], ...(isAdmin ? [['users', 'Users'] as ['users', string]] : [])];

  return (
    <div className="shell">
      <nav className="side">
        <div className="brand">Command and Alert Hub</div>
        {tabs.map(([k, label]) => <button key={k} className={`tab ${tab === k ? 'active' : ''}`} onClick={() => setTab(k)}>{label}</button>)}
                <button className="tab only-mobile" onClick={logout}>Sign out</button>
        <div className="me">
          {auth.username} <span className="badge">{auth.role.toLowerCase()}</span><br />
          <button style={{ marginTop: 8 }} onClick={logout}>Sign out</button>
        </div>
      </nav>

      <main className="content">
        {error && <p className="err" role="alert">{error}</p>}

        {tab === 'devices' && (<>
          <h1>Devices</h1>            
          <div className="list">
            {devices.length === 0 && <p className="muted">No devices yet.{isAdmin ? ' Register one below.' : ' Ask an admin to register one.'}</p>}
            {devices.map((d) => (
              <div className="item" key={d.id}>
                <div className="row between">
                  <div><span className={`dot ${d.online ? 'on' : ''}`} />{d.name}</div>
                  {isAdmin && (
                    <div className="row">
                      {!d.online && <button onClick={() => wake(d)}>Wake</button>}
                      <button onClick={() => editMac(d)}>MAC</button>
                      <button onClick={() => downloadSetup(d)}>Setup file</button>
                      <button className="danger" onClick={() => removeDevice(d)}>Remove</button>
                    </div>
                  )}
                </div>
                <div className="muted">{d.online ? statsLine(d) : 'Offline. Commands will queue until it reconnects.'}</div>
                <div className="cmds">
                  {!defs.some((f) => f.deviceId === d.id) && <div className="muted">No commands yet.</div>}
                  {defs.filter((f) => f.deviceId === d.id).map((f) => {
                    const last = cmds.find((c) => c.deviceId === d.id && c.name === f.name);
                    const busy = !!last && ['QUEUED', 'DELIVERED', 'RUNNING'].includes(last.status);
                    const label = !busy ? 'Run' : last?.status === 'QUEUED' ? 'Queued' : 'Running...';
                    return (
                      <div className="cmdrow" key={f.id}>
                        <div className="tip" tabIndex={0}>
                          <span className="cname">{f.name}</span>
                          <span className="info" aria-hidden>i</span>
                          {last && <span className={`chip ${last.status}`} title="Last run">{last.status.toLowerCase()}</span>}
                          <div className="tip-body" role="tooltip">
                            <b>What it does</b><p>{f.description}</p>
                            <b>Expected output</b><pre>{f.expectedOutput || 'No example provided.'}</pre>
                            {f.script && <><b>Command</b><pre>{f.script}</pre></>}
                          </div>
                        </div>
                        <div className="row">
                          <button className="solid" disabled={!mayRun(f) || busy} title={mayRun(f) ? '' : 'Your role cannot run this command'} onClick={() => run(d, f.name)}>{label}</button>
                          {isAdmin && <button onClick={() => setEditing({ deviceId: d.id, def: f })}>Edit</button>}
                          {isAdmin && <button className="danger" onClick={() => removeDef(f)}>Delete</button>}
                        </div>
                      </div>
                    );
                  })}
                  {editing?.deviceId === d.id && <CommandForm key={editing.def?.id ?? 'new'} defaultOs={osOf(d)} init={{ ...editing.def, deviceId: d.id }} call={call}
                    onDone={() => { setEditing(null); loadDefs(); }} onCancel={() => setEditing(null)} />}
                  {isAdmin && editing?.deviceId !== d.id && <button style={{ marginTop: 10 }} onClick={() => setEditing({ deviceId: d.id })}>Add command</button>}
                </div>
              </div>
            ))}
          </div>

          {isAdmin && (<>
            <h2>Register a device</h2>
            <form className="form" onSubmit={addDevice}>
              <input name="name" placeholder="Name, e.g. Office PC" required />
              <input name="mac" placeholder="MAC address (optional, for Wake)" />
              <button className="solid">Register and download setup file</button>
            </form>
            <p className="muted">Put the downloaded agent.properties in the agent folder on that computer, then start the agent. No token copying.</p>
          </>)}

          <h2>Recent commands</h2>
          <div className="list">
            {cmds.length === 0 && <p className="muted">Run a command to see it move through the pipeline.</p>}
            {cmds.map((c) => (
              <div className="item" key={c.id}>
                <div>{c.name} <span className="muted">on {nameOf(c.deviceId)}{c.requestedBy ? `, by ${c.requestedBy}` : ''}</span></div>
                <Rail status={c.status} />
                {c.output && <pre>{c.output}</pre>}
              </div>
            ))}
          </div>
        </>)}

        {tab === 'alerts' && (<>
          <h1>Alerts</h1>
            {isAdmin && <button className="danger" onClick={clearHistory}>Clear history</button>}
          <div className="list">
            {events.length === 0 && <p className="muted">Nothing yet. Scripts can post to /api/ingest with a device token.</p>}
            {events.map((e) => (
              <div className="item" key={e.id}>
                <span className={`sev-${e.severity}`}>{e.severity.toLowerCase()}</span> {e.message}
                <div className="muted">{nameOf(e.deviceId)}, {new Date(e.createdAt).toLocaleString()}</div>
              </div>
            ))}
          </div>
        </>)}

        {tab === 'users' && isAdmin && (<>
          <h1>Users</h1>
          <form className="form" onSubmit={addUser}>
            <input name="username" placeholder="Username" required />
            <input name="password" type="password" placeholder="Password (8+ characters)" required />
            <select name="role" defaultValue="VIEWER" aria-label="Role">
              <option value="VIEWER">Viewer: read only</option>
              <option value="OPERATOR">Operator: can run commands</option>
              <option value="ADMIN">Admin: full access</option>
            </select>
            <button className="solid">Add user</button>
          </form>
          <div className="list" style={{ marginTop: 16 }}>
            {users.map((u) => (
              <div className="item row between" key={u.id}>
                <div>{u.username} <span className="badge">{u.role.toLowerCase()}</span></div>
                <button className="danger" disabled={u.username === auth.username} onClick={() => removeUser(u)}>Delete</button>
              </div>
            ))}
          </div>
        </>)}
      </main>
    </div>
  );
}
