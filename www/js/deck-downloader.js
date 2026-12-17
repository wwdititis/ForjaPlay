/* Forja Play — download de decks do GitHub. */
(() => {
  'use strict';
  const API = 'https://api.github.com/repos/wwdititis/forja-play/contents/';
  const storage = () => window.DeckStorage;
  let busy = false;
  const idFor = name => 'gh-' + Array.from(new TextEncoder().encode(name), b => b.toString(16).padStart(2,'0')).join('');
  async function request(url) {
    const r = await fetch(url, {cache:'no-store'});
    if (!r.ok) throw new Error(`HTTP ${r.status}: ${r.status === 403 || r.status === 429 ? 'limite de acesso ou acesso negado' : url}`);
    return r;
  }
  async function listing(path) {
    const data = await (await request(API + path.split('/').map(encodeURIComponent).join('/'))).json();
    if (!Array.isArray(data)) throw new Error('Resposta inválida do GitHub');
    return data;
  }
  async function isDownloaded(name) {
    return (await storage().listDecks()).some(d => (d.remoteFolder===name || d.id === idFor(name)) && d.downloadComplete === true);
  }
  async function listAvailableDecks() {
    const local = await storage().listDecks();
    return (await listing('decks')).filter(x => x.type === 'dir').map(x => ({name:x.name,id:idFor(x.name),downloaded:local.some(d=>(d.remoteFolder===x.name||d.id===idFor(x.name))&&d.downloadComplete===true)}));
  }
  function base64(blob) {
    return new Promise((resolve,reject)=>{const reader=new FileReader();reader.onload=()=>resolve(reader.result);reader.onerror=()=>reject(reader.error);reader.readAsDataURL(blob);});
  }
  async function downloadDeck(name, onProgress = () => {}, replacing = null) {
    if (busy) throw new Error('Já existe um download em andamento');
    if (typeof name !== 'string' || !name || /[\/\\]/.test(name) || name === '.' || name === '..') throw new Error('Nome de deck inválido');
    busy=true;
    const id=replacing?idFor(name)+'-v'+Date.now():idFor(name); let created=false, committed=false;
    const progress = (done,total,file) => {try {onProgress({done,total,file,percent:Math.round(done*100/total)});} catch(e){console.warn(e);}};
    try {
      const old=(await storage().listDecks()).find(d=>d.id===id || (!replacing&&d.remoteFolder===name&&d.downloadComplete));
      if(old?.downloadComplete) throw new Error('Deck já baixado');
      if(old) await storage().deleteDeck(id);
      const files=await listing('decks/'+name);
      const list=files.find(x=>x.type==='file'&&x.name.toLowerCase()==='deck.txt');
      const images=files.filter(x=>x.type==='file'&&/\.webp$/i.test(x.name));
      if(!list?.download_url || !images.length) throw new Error('Deck sem lista ou imagens');
      const total=images.length+1;
      progress(0,total,'deck.txt');
      const deckText=await (await request(list.download_url)).text();
      const meta={name:replacing?.name||name,source:'github',remoteFolder:name,downloadComplete:false,images:[]};
      await storage().saveDeck(id,deckText,meta); created=true;
      progress(1,total,'deck.txt');
      for(let i=0;i<images.length;i++) {
        const item=images[i];
        if(!item.download_url) throw new Error('URL ausente: '+item.name);
        const filename=`card-${i}.webp`;
        const source=item.sha?`github:${item.sha}`:null;
        if(!await storage().reuseImage(id,filename,source)){
        const blob=await (await request(item.download_url)).blob();
        if(!blob.size) throw new Error('Imagem vazia: '+item.name);
        await storage().saveImage(id,filename,await base64(blob),source);
        }
        meta.images.push({originalName:item.name,filename});
        progress(i+2,total,item.name);
      }
      const result=await storage().saveDeck(id,deckText,{...meta,downloadComplete:true}); committed=true;
      if(replacing){if(await storage().getLastDeck()===replacing.id)await storage().setLastDeck(id);await storage().deleteDeck(replacing.id);}
      return result;
    } catch(e) {
      if(created&&!committed) {try {await storage().deleteDeck(id);} catch(cleanup){throw new Error(`${e.message}; falha na limpeza: ${cleanup.message}`);}}
      throw e;
    } finally {busy=false;}
  }
  window.DeckDownloader=Object.freeze({listAvailableDecks,downloadDeck,isDownloaded});
})();
