/* Forja Play — armazenamento privado de decks (Capacitor Android). */
(() => {
  'use strict';
  const ROOT = 'decks', INDEX = `${ROOT}/index.json`, DIR = 'DATA';
  const plugins = () => {
    const p = window.Capacitor?.Plugins;
    if (!window.Capacitor?.isNativePlatform() || !p?.Filesystem || !p?.Preferences) throw new Error('Armazenamento nativo indisponível');
    return p;
  };
  const fs = () => plugins().Filesystem;
  const safe = value => {
    if (typeof value !== 'string' || !/^[a-zA-Z0-9_-]+$/.test(value)) throw new Error('ID inválido');
    return value;
  };
  const imageName = value => {
    if (typeof value !== 'string' || !/^[a-zA-Z0-9_-]+\.(webp|png|jpg|jpeg)$/i.test(value)) throw new Error('Nome de imagem inválido');
    return value;
  };
  const folder = id => `${ROOT}/${safe(id)}`;
  async function mkdir(path) {
    try { await fs().mkdir({path, directory: DIR, recursive: true}); }
    catch (e) { const s = await fs().stat({path, directory: DIR}); if (s.type !== 'directory') throw e; }
  }
  async function read(path) {
    const r = await fs().readFile({path, directory: DIR, encoding: 'utf8'});
    return r.data;
  }
  async function write(path, data) {
    await fs().writeFile({path, data, directory: DIR, encoding: 'utf8', recursive: true});
  }
  let initialized = false;
  async function init() {
    if (initialized) return;
    await mkdir(ROOT);
    const {files} = await fs().readdir({path: ROOT, directory: DIR});
    if (!files.some(f => f.name === 'index.json')) await write(INDEX, '[]');
    initialized = true;
  }
  let queue = Promise.resolve();
  function serial(fn) { const p = queue.then(fn); queue = p.catch(() => {}); return p; }
  async function list() { await init(); return JSON.parse(await read(INDEX)); }
  const CACHE = 'shared-images';
  const digest = async data => Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(data))), b=>b.toString(16).padStart(2,'0')).join('');
  const refPath = (id,name) => `${folder(id)}/refs/${imageName(name)}.json`;
  async function optional(path) { try { return await read(path); } catch(e) { return null; } }
  async function exists(path) { try { await fs().stat({path,directory:DIR}); return true; } catch(e) { return false; } }
  async function attach(id,name,data,source) {
    const raw=data.replace(/^data:[^,]+,/, '').replace(/\s/g,'');
    const hash=await digest(raw), ext=name.split('.').pop().toLowerCase(), file=`${hash}.${ext}`;
    if(!await exists(`${CACHE}/${file}`)) await fs().writeFile({path:`${CACHE}/${file}`,directory:DIR,data:raw,recursive:true});
    await write(refPath(id,name),file);
    if(source) await write(`${CACHE}/aliases/${await digest(source)}.json`,file);
    return file;
  }
  async function reuse(id,name,source) {
    if(!source) return false;
    const file=await optional(`${CACHE}/aliases/${await digest(source)}.json`);
    if(!file || !/^[a-f0-9]{64}\.(webp|png|jpg|jpeg)$/.test(file) || !await exists(`${CACHE}/${file}`)) return false;
    await write(refPath(id,name),file); return true;
  }
  async function migrate() {
    for(const d of await list()) {
      const path = `${folder(d.id)}/images`;
      if (!await exists(path)) continue;
      const legacy = new Set((await fs().readdir({path,directory:DIR})).files.map(f=>f.name));
      for(const item of d.images||[]) {
      const name=imageName(item.filename), old=`${folder(d.id)}/images/${name}`;
      if(!legacy.has(name)) continue;
      const r=await fs().readFile({path:old,directory:DIR});
      await attach(d.id,name,r.data,null);
      await fs().deleteFile({path:old,directory:DIR});
      }
    }
  }
  async function collect() {
    if(!await exists(CACHE)) return;
    const used=new Set();
    // Scan every deck directory, including incomplete downloads.
    for(const d of (await fs().readdir({path:ROOT,directory:DIR})).files) {
      if(d.type!=='directory') continue;
      const path=`${ROOT}/${d.name}/refs`;
      if(!await exists(path)) continue;
      for(const f of (await fs().readdir({path,directory:DIR})).files) used.add(await read(`${path}/${f.name}`));
    }
    for(const f of (await fs().readdir({path:CACHE,directory:DIR})).files) if(/^[a-f0-9]{64}\.(webp|png|jpg|jpeg)$/.test(f.name)&&!used.has(f.name)) await fs().deleteFile({path:`${CACHE}/${f.name}`,directory:DIR});
  }
  // Strict scan: errors abort cleanup rather than treating unreadable references as absent.
  async function storageScan() {
    const entries = async path => (await fs().readdir({path,directory:DIR})).files;
    const refs = new Map(), shared = new Map(), orphans = [];
    let metadata=0, legacy=0, sharedBytes=0, orphanBytes=0, saved=0, legacyCount=0;
    const decks=await list();
    async function walk(path, visit) {
      for(const f of await entries(path)) {
        const full=`${path}/${f.name}`;
        if(f.type==='directory') await walk(full,visit);
        else await visit(full,f);
      }
    }
    const size=async(path,f)=>Number(f.size ?? (await fs().stat({path,directory:DIR})).size);
    await walk(ROOT,async(path,f)=>{
      const n=await size(path,f);
      if(/\/refs\/[^/]+\.json$/.test(path)) {
        const target=await read(path);
        if(!/^[a-f0-9]{64}\.(webp|png|jpg|jpeg)$/.test(target)) throw Error('Referência de imagem inválida');
        refs.set(target,(refs.get(target)||0)+1);
      }
      if(/\/images\/[^/]+$/.test(path)){legacy+=n;legacyCount++;}else metadata+=n;
    });
    const root=await entries('');
    if(root.some(f=>f.name===CACHE&&f.type==='directory')) await walk(CACHE,async(path,f)=>{
      const n=await size(path,f);
      if(path===`${CACHE}/${f.name}`&&/^[a-f0-9]{64}\.(webp|png|jpg|jpeg)$/.test(f.name)){
        shared.set(f.name,n); const count=refs.get(f.name)||0;
        if(count){sharedBytes+=n;saved+=(count-1)*n;}else{orphanBytes+=n;orphans.push(path);}
      }else metadata+=n;
    });
    for(const name of refs.keys()) if(!shared.has(name)) throw Error('Imagem referenciada ausente: '+name);
    return {total:metadata+legacy+sharedBytes+orphanBytes,images:legacy+sharedBytes,metadata,orphanBytes,orphans,saved,unique:shared.size-orphans.length+legacyCount,decks:decks.filter(d=>d.downloadComplete===true).length};
  }
  const api = {
    storageStats: () => serial(storageScan),
    cleanUnusedImages: () => serial(async()=>{
      const scan=await storageScan();
      for(const path of scan.orphans) await fs().deleteFile({path,directory:DIR});
      return storageScan();
    }),
    init: () => serial(async()=>{
      await init();
      const prefs = plugins().Preferences;
      const key = 'forja.sharedImagesMigration.v1';
      if ((await prefs.get({key})).value !== 'complete') {
        await migrate();
        await prefs.set({key,value:'complete'});
      }
    }),
    listDecks: () => serial(list),
    saveDeck: (id, deckText, metadata = {}) => serial(async () => {
      const path = folder(id), items = await list();
      if (typeof deckText !== 'string' || !deckText.trim()) throw new Error('Lista vazia');
      await mkdir(`${path}/images`);
      const meta = {...metadata, id, name: metadata.name || id, updatedAt: new Date().toISOString()};
      await write(`${path}/deck.txt`, deckText);
      await write(`${path}/metadata.json`, JSON.stringify(meta));
      await write(INDEX, JSON.stringify([...items.filter(x => x.id !== id), meta]));
      return meta;
    }),
    getDeck: id => serial(async () => ({metadata: JSON.parse(await read(`${folder(id)}/metadata.json`)), deckText: await read(`${folder(id)}/deck.txt`)})),
    deleteDeck: id => serial(async () => {
      const items = await list();
      if (!items.some(x => x.id === id)) return false;
      await fs().rmdir({path: folder(id), directory: DIR, recursive: true});
      await write(INDEX, JSON.stringify(items.filter(x => x.id !== id)));
      if (await api.getLastDeck() === id) await plugins().Preferences.remove({key:'forja.lastDeck'});
      try { await collect(); } catch(e) { console.warn(e); }
      return true;
    }),
    saveImage: (id,name,data,source) => serial(async()=>{
      if(!(await list()).some(x=>x.id===id)) throw Error('Deck não encontrado');
      await attach(id,imageName(name),data,source);
    }),
    reuseImage: (id,name,source) => serial(async()=>{
      if(!(await list()).some(x=>x.id===id)) throw Error('Deck não encontrado');
      return reuse(id,imageName(name),source);
    }),
    getImageUrl: (id,name) => serial(async()=>{
      name=imageName(name);
      let file=await optional(refPath(id,name));
      const old=`${folder(id)}/images/${name}`;
      if(!file && await exists(old)) {
        const r=await fs().readFile({path:old,directory:DIR});
        file=await attach(id,name,r.data,null);
        await fs().deleteFile({path:old,directory:DIR});
      }
      const path=file?`${CACHE}/${file}`:old;
      await fs().stat({path,directory:DIR});
      return window.Capacitor.convertFileSrc((await fs().getUri({path,directory:DIR})).uri);
    }),
    setLastDeck: id => plugins().Preferences.set({key:'forja.lastDeck', value:safe(id)}),
    getLastDeck: async () => (await plugins().Preferences.get({key:'forja.lastDeck'})).value
  };
  window.DeckStorage = Object.freeze(api);
})();
