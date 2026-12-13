/* MacroFit optional Supabase sync. Local journal is always available. */
(() => {
  'use strict';
  const CONFIG = { url: 'https://srkmqaprzqgvwsnzofhi.supabase.co', anonKey: 'sb_publishable_-27XgckckbIlYF5gCEcnJA_XKw1kvNA' }; // Fill from your Supabase Project Settings > API
  const KEY = 'macrofit_journal_v2';
  const OWNER_KEY = 'macrofit_journal_owner_v1';
  let client, user, ready = false, uploading = false, timer, lastCloud = '', epoch = 0, signingOut = false;
  const el = id => document.getElementById(id);
  const status = text => { if(el('cloud-sync-status')) el('cloud-sync-status').textContent=text; };
  const valid = x => x && typeof x==='object' && x.days && typeof x.days==='object' && Array.isArray(x.customFoods);
  const local = () => { try { return JSON.parse(localStorage.getItem(KEY)); } catch { return null; } };
  const stamp = () => new Date().toISOString();
  // Normalise JSONB key ordering and ignore empty placeholder days created during rendering.
  function canonical(value) {
    if (Array.isArray(value)) return value.map(canonical);
    if (value && typeof value === 'object') {
      return Object.fromEntries(Object.keys(value).sort().map(k => [k,canonical(value[k])]));
    }
    return value;
  }
  async function fingerprint(journal) {
    if (!valid(journal)) return null;
    const cleaned = structuredClone(journal);
    for (const key of Object.keys(cleaned.days)) {
      const day = cleaned.days[key];
      if (day && Object.values(day).every(x => Array.isArray(x) && x.length === 0)) delete cleaned.days[key];
    }
    const bytes = new TextEncoder().encode(JSON.stringify(canonical(cleaned)));
    const digest = await crypto.subtle.digest('SHA-256',bytes);
    return 'sha256:'+Array.from(new Uint8Array(digest),n=>n.toString(16).padStart(2,'0')).join('');
  }
  const owner = () => localStorage.getItem(OWNER_KEY);
  const context = () => user ? {id:user.id, epoch} : null;
  const active = ctx => !!ctx && user?.id===ctx.id && epoch===ctx.epoch;
  const ownsLocal = ctx => active(ctx) && owner()===ctx.id;
  function claim(ctx) {
    if (!active(ctx) || (owner() && owner()!==ctx.id)) return false;
    localStorage.setItem(OWNER_KEY,ctx.id);
    return ownsLocal(ctx);
  }
  const baselineKey = ctx => 'macrofit_cloud_baseline_' + ctx.id;
  const baseline = ctx => {
    const stored=localStorage.getItem(baselineKey(ctx));
    return /^sha256:[0-9a-f]{64}$/.test(stored||'')?stored:null;
  };
  const recordBaseline = (ctx,fp) => {if(fp && ownsLocal(ctx))localStorage.setItem(baselineKey(ctx),fp);};
  const hideChoice = () => el('cloud-choice').classList.add('hidden');
  function setButtons(signedIn){
    el('cloud-email').classList.toggle('hidden',signedIn);
    el('cloud-signin').classList.toggle('hidden',signedIn);
    el('cloud-refresh').classList.toggle('hidden',!signedIn);
    el('cloud-signout').classList.toggle('hidden',!signedIn);
  }
  function showChoice(message,hasRemote=true) {
    ready=false;status(message);
    el('cloud-use-remote').classList.toggle('hidden',!hasRemote);
    el('cloud-choice').classList.remove('hidden');
  }
  function activate(nextUser) {
    user=nextUser;epoch++;ready=false;uploading=false;lastCloud='';
    clearTimeout(timer);hideChoice();
    return context();
  }
  async function remote(ctx) {
    if(!active(ctx)) return null;
    const {data,error}=await client.from('macrofit_journals').select('journal,updated_at').eq('user_id',ctx.id).maybeSingle();
    if(error) throw error;
    return data;
  }
  async function upload(ctx,force=false) {
    if(!ready || uploading || !ownsLocal(ctx)) return;
    const snapshot=localStorage.getItem(KEY), payload=local();
    if(!valid(payload)) return;
    uploading=true;
    status('Uploading changes…');
    try {
      const localFP=await fingerprint(payload);
      if(!ownsLocal(ctx)) return;
      if(!force) {
        const r=await remote(ctx);
        const remoteFP=r?await fingerprint(r.journal):null;
        if(!ownsLocal(ctx) || !ready) return;
        if(localStorage.getItem(KEY)!==snapshot) {
          if(r)showChoice('Local journal changed during sync · choose a copy');
          else localChanged();
          return;
        }
        if(r && localFP===remoteFP) {
          lastCloud=r.updated_at;recordBaseline(ctx,localFP);status('Already synced');return;
        }
        if(r && r.updated_at!==lastCloud) {
          if(localFP===baseline(ctx)) {download(ctx,r,remoteFP,snapshot);return;}
          showChoice('Both devices changed · choose a copy');return;
        }
      }
      if(!ownsLocal(ctx) || !ready) return;
      if(localStorage.getItem(KEY)!==snapshot) {
        if(force)showChoice('Local journal changed during sync · confirm the new copy',!!lastCloud);
        else localChanged();
        return;
      }
      const {error}=await client.from('macrofit_journals').upsert({user_id:ctx.id,journal:payload,updated_at:stamp()},{onConflict:'user_id'});
      if(error) throw error;
      if(!ownsLocal(ctx)) return;
      const r=await remote(ctx);
      if(!ownsLocal(ctx)) return;
      lastCloud=r?.updated_at||'';recordBaseline(ctx,localFP);status('Synced · '+new Date().toLocaleTimeString());
    } catch(e){if(ownsLocal(ctx))status('Sync failed · local changes retained');console.error('Cloud sync',e);}
    finally {if(active(ctx))uploading=false;}
  }
  function download(ctx,r,remoteFP,snapshot){
    if(!ownsLocal(ctx)) return;
    if(!r || !remoteFP) throw new Error('Invalid cloud backup');
    if(localStorage.getItem(KEY)!==snapshot) {
      showChoice('Local journal changed during sync · choose a copy');return;
    }
    const backup=local();
    if(backup) localStorage.setItem('macrofit_pre_cloud_backup_'+Date.now(),JSON.stringify(backup));
    localStorage.setItem(KEY,JSON.stringify(r.journal));
    lastCloud=r.updated_at;
    recordBaseline(ctx,remoteFP);
    ready=true;
    location.reload();
  }
  async function connect(ctx = context()) {
    if(!user) {ready=false;setButtons(false);status('Signed out · data stays local');return;}
    if(!active(ctx)) return;
    setButtons(true);hideChoice();
    if(owner() && !ownsLocal(ctx)) {
      status('Cloud sync off · this browser’s journal is linked to another account. Use a separate browser profile.');
      return;
    }
    status('Signed in · checking cloud journal');
    const snapshot=localStorage.getItem(KEY);
    try {
      const r=await remote(ctx);
      if(!active(ctx) || (owner() && !ownsLocal(ctx))) return;
      // Existing local data without a recorded owner must never be claimed implicitly.
      // Even a missing cloud row can belong to a different signed-in account.
      if(!owner() && localStorage.getItem(KEY)!==null) {
        showChoice(r?'Unlinked local journal · choose a copy or use a separate browser profile'
                    :'Unlinked local journal · explicitly link it to this account to upload',!!r);
        return;
      }
      if(!owner() && !claim(ctx)) return;
      if(!ownsLocal(ctx)) return;
      el('cloud-use-remote').classList.remove('hidden');
      if(!r) {ready=true;lastCloud='';status('No cloud journal · ready to upload'); await upload(ctx); return;}
      lastCloud=r.updated_at;
      const localFP=await fingerprint(local()), remoteFP=await fingerprint(r.journal);
      if(!ownsLocal(ctx)) return;
      if(!remoteFP) throw new Error('Invalid cloud backup');
      if(localStorage.getItem(KEY)!==snapshot) {
        showChoice('Local journal changed during sync · choose a copy');return;
      }
      if(snapshot===null) {download(ctx,r,remoteFP,snapshot);return;}
      if(localFP===remoteFP) {
        recordBaseline(ctx,localFP);ready=true;hideChoice();status('Synced');return;
      }
      const prior=baseline(ctx);
      if(prior && prior===localFP) {download(ctx,r,remoteFP,snapshot);return;}
      if(prior && prior===remoteFP) {
        ready=true;hideChoice();await upload(ctx);return;
      }
      showChoice('Desktop and cloud differ · choose a copy (back up first)');
    } catch(e){if(active(ctx))status('Cloud unavailable · data stays local');console.error(e);}
  }
  async function init(){
    if(!window.supabase || !CONFIG.url || !CONFIG.anonKey) {
      status('Not configured · local data stays on this device');
      el('cloud-signin').disabled=true;
      el('cloud-signin').title='Add Supabase project URL and publishable key to cloud-sync.js';
      return;
    }
    client=window.supabase.createClient(CONFIG.url,CONFIG.anonKey,{auth:{persistSession:true,autoRefreshToken:true,detectSessionInUrl:true}});
    el('cloud-signin').onclick=async()=>{
      const email=el('cloud-email').value.trim();
      if(!email) return status('Enter your email address');
      const {error}=await client.auth.signInWithOtp({email,options:{emailRedirectTo:location.origin+location.pathname}});
      status(error?'Sign-in failed: '+error.message:'Check your email for a sign-in link');
    };
    el('cloud-signout').onclick=async()=>{
      signingOut=true;activate(null);
      try {
        const {error}=await client.auth.signOut();
        if(error) throw error;
        await connect();
      } catch(e) {setButtons(false);status('Could not confirm sign-out · cloud sync disabled');}
      finally {signingOut=false;}
    };
    el('cloud-refresh').onclick=async()=>{ready=false;await connect();};
    el('cloud-use-remote').onclick=async()=>{
      const ctx=context();
      if(!active(ctx) || (owner() && !ownsLocal(ctx))) return;
      if(!owner() && !confirm('Replace this browser’s journal with the signed-in account’s cloud copy? The current journal will be backed up on this browser.')) return;
      const snapshot=localStorage.getItem(KEY);
      try {
        const r=await remote(ctx);
        const remoteFP=await fingerprint(r?.journal);
        if(!active(ctx) || !remoteFP) return;
        if(localStorage.getItem(KEY)!==snapshot) {
          showChoice('Local journal changed during sync · choose a copy');return;
        }
        if(!ownsLocal(ctx) && !claim(ctx)) return;
        download(ctx,r,remoteFP,snapshot);
      } catch(e){if(active(ctx))status('Download failed · local data preserved');}
    };
    el('cloud-use-local').onclick=async()=>{
      const ctx=context();
      if(!active(ctx) || (owner() && !ownsLocal(ctx)) || !valid(local())) return;
      const warning=owner()
        ? 'Replace the cloud journal with this device’s journal? Save JSON backups from both devices first.'
        : 'Link and upload this browser’s journal to '+(user.email||'the signed-in account')+'? Continue only if the journal belongs to that account.';
      if(!confirm(warning) || (!ownsLocal(ctx) && !claim(ctx))) return;
      ready=true;hideChoice();await upload(ctx,true);
    };
    const {data}=await client.auth.getUser();
    const initial=activate(data.user);
    client.auth.onAuthStateChange((_event,session)=>{
      if(signingOut || (session?.user?.id||null)===(user?.id||null)) return;
      const next=activate(session?.user||null);
      const generation=epoch;
      setTimeout(()=>{if(epoch===generation)connect(next);},0);
    });
    if(epoch===1)await connect(initial);
    window.addEventListener('online',()=>{if(ready) upload(context());});
    window.addEventListener('storage',e=>{if(e.key===KEY&&ready) localChanged();});
  }
  function localChanged(){if(!ready)return;const ctx=context();clearTimeout(timer);timer=setTimeout(()=>upload(ctx),1000);}
  window.MacroFitCloud={init,localChanged};
})();
