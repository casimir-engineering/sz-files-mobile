// What the relay keeps on disk: its signing secret, and one record per approved AI app (a "grant") so tokens keep
// refreshing across relay restarts. A grant holds the device and connector it belongs to, the client's id and name,
// and the SHA-256 of its current refresh token. No files, no tool calls, no addresses. The phone is the source of
// truth: every time it connects it sends the grants it still has, and the relay drops the others.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';

export class Store {
  constructor(dir) {
    this.dir = dir;
    fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
    this.secret = this.#loadSecret();
    this.file = path.join(dir, 'grants.json');
    this.grants = new Map();
    try {
      for (const g of JSON.parse(fs.readFileSync(this.file, 'utf8'))) this.grants.set(g.id, g);
    } catch (e) {
      if (e.code !== 'ENOENT') throw e;
    }
    this.byRefresh = new Map([...this.grants.values()].map((g) => [g.refresh, g.id]));
  }

  #loadSecret() {
    const f = path.join(this.dir, 'secret');
    try {
      return Buffer.from(fs.readFileSync(f, 'utf8').trim(), 'hex');
    } catch (e) {
      if (e.code !== 'ENOENT') throw e;
      const s = crypto.randomBytes(32);
      fs.writeFileSync(f, s.toString('hex') + '\n', { mode: 0o600 });
      return s;
    }
  }

  #save() {
    const tmp = this.file + '.tmp';
    fs.writeFileSync(tmp, JSON.stringify([...this.grants.values()]), { mode: 0o600 });
    fs.renameSync(tmp, this.file);
  }

  get(id) { return this.grants.get(id); }

  findByRefresh(hash) {
    const id = this.byRefresh.get(hash);
    return id ? this.grants.get(id) : undefined;
  }

  put(grant) {
    const old = this.grants.get(grant.id);
    if (old) this.byRefresh.delete(old.refresh);
    this.grants.set(grant.id, grant);
    this.byRefresh.set(grant.refresh, grant.id);
    this.#save();
  }

  delete(id) {
    const g = this.grants.get(id);
    if (!g) return false;
    this.grants.delete(id);
    this.byRefresh.delete(g.refresh);
    this.#save();
    return true;
  }

  /** Keeps only the grants of `dev` listed in `keep`; returns the ids dropped. */
  sync(dev, keep) {
    const set = new Set(keep);
    const dropped = [];
    for (const g of [...this.grants.values()]) {
      if (g.dev === dev && !set.has(g.id)) {
        this.grants.delete(g.id);
        this.byRefresh.delete(g.refresh);
        dropped.push(g.id);
      }
    }
    if (dropped.length) this.#save();
    return dropped;
  }

  countFor(dev) {
    let n = 0;
    for (const g of this.grants.values()) if (g.dev === dev) n++;
    return n;
  }
}
