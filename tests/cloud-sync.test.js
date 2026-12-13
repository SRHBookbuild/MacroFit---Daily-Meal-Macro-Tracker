const vm=require('node:vm'), assert=require('node:assert/strict');
const source=require('node:fs').readFileSync(require('node:path').resolve(__dirname,'..','cloud-sync.js'),'utf8'), KEY='macrofit_journal_v2', OWNER='macrofit_journal_owner_v1';
const A={id:'acct-A',email:'a@local.invalid'}, B={id:'acct-B',email:'b@local.invalid'};
const J={days:{'2026-01-01':{breakfast:[{name:'synthetic',calories:5}]}},customFoods:[]};
function deferred(){let resolve;const promise=new Promise(r=>resolve=r);return {promise, resolve};}
function fixture({u=A, local=J, owner=null, rows={}, confirm=true, readGuard=null}={}){
  const data=new Map(), els=new Map(), writes=[], listeners={};
  if(local!==null)data.set(KEY,JSON.stringify(local)); if(owner)data.set(OWNER,owner);
  let callback, reloads=0, uid=u?.id||null;
  const r={
    from(table){
      assert.equal(table,'macrofit_journals'); let selected;
      const query={select(){return query;},eq(field,id){assert.equal(field,'user_id');selected=id;return query;},
        async maybeSingle(){if(readGuard)await readGuard(selected);return {data:rows[selected]||null};},
        async upsert(record){assert.equal(record.user_id,uid);writes.push(record);rows[record.user_id]={journal:record.journal,updated_at:record.updated_at};return {};}};return query;},
    auth:{async getUser(){return {data:{user:u}}},onAuthStateChange(fn){callback=fn;},async signOut(){uid=null;callback('SIGNED_OUT',null);return {};}}
  };
  const doc={getElementById(id){if(!els.has(id)){const set=new Set();els.set(id,{classList:{add:k=>set.add(k),remove:k=>set.delete(k),toggle:(k,v)=>v?set.add(k):set.delete(k),contains:k=>set.has(k)}});}return els.get(id);}};
  const window={supabase:{createClient:()=>r},addEventListener:(k,fn)=>{listeners[k]=fn;}};
  vm.runInNewContext(source,{window, document:doc, localStorage:{getItem:k=>data.get(k)??null,setItem:(k,v)=>data.set(k,v)}, location:{reload(){reloads++;}},console,confirm:()=>confirm,setTimeout,clearTimeout,structuredClone,TextEncoder,crypto:require('node:crypto').webcrypto});
  return {app:window.MacroFitCloud, el:doc.getElementById,data,writes,reloads:()=>reloads,listeners,
    setUser(next){uid=next?.id||null;callback('SESSION',next?{user:next}:null);}};
}
const tick=()=>new Promise(r=>setTimeout(r,10));
(async()=>{
  let f=fixture();
  await f.app.init(); assert.equal(f.writes.length,0);assert.equal(f.data.has(OWNER),false);assert.equal(f.el('cloud-choice').classList.contains('hidden'),false);
  await f.el('cloud-use-local').onclick();
  assert.equal(f.data.get(OWNER),A.id);assert.deepEqual(JSON.parse(JSON.stringify(f.writes[0].journal)),J);
  f.setUser(B);await tick();assert.equal(f.writes.length,1);assert.equal(f.data.get(OWNER),A.id);assert.deepEqual(JSON.parse(f.data.get(KEY)),J);
  assert.match(f.el('cloud-sync-status').textContent,/another account/);
  await f.el('cloud-use-local').onclick();assert.equal(f.writes.length,1);

  f=fixture({confirm:false});await f.app.init();await f.el('cloud-use-local').onclick();
  assert.equal(f.writes.length,0);assert.equal(f.data.has(OWNER),false);

  f=fixture({owner:A.id});await f.app.init();assert.equal(f.writes.length,1);assert.equal(f.writes[0].user_id,A.id);
  await f.el('cloud-signout').onclick();assert.equal(f.data.get(OWNER),A.id);assert.deepEqual(JSON.parse(f.data.get(KEY)),J);

  f=fixture({local:null,rows:{[A.id]:{journal:J,updated_at:'1'}}});await f.app.init();
  assert.equal(f.writes.length,0);assert.equal(f.data.get(OWNER),A.id);assert.deepEqual(JSON.parse(f.data.get(KEY)),J);assert.equal(f.reloads(),1);

  const gate=deferred(); f=fixture({owner:A.id,readGuard:id=>id===A.id?gate.promise:null});
  const boot=f.app.init();await tick();f.setUser(B);gate.resolve();await boot;await tick();
  assert.equal(f.writes.length,0);assert.equal(f.data.get(OWNER),A.id);assert.equal(f.reloads(),0);

  f=fixture({rows:{[A.id]:{journal:J,updated_at:'1'}}});await f.app.init();
  assert.equal(f.reloads(),0);await f.el('cloud-use-remote').onclick();assert.equal(f.reloads(),1);
  assert.equal(f.data.get(OWNER),A.id);assert.ok([...f.data.keys()].some(k=>k.startsWith('macrofit_pre_cloud_backup_')));
  const moved=deferred();
  const priorCloud={days:{},customFoods:[]};
  f=fixture({owner:A.id,rows:{[A.id]:{journal:priorCloud,updated_at:'cloud-1'}},readGuard:()=>moved.promise});
  const fetching=f.app.init();await tick();f.data.set(KEY,JSON.stringify({...J,weights:{'2026-01-01':80}}));moved.resolve();await fetching;
  assert.equal(f.reloads(),0);assert.equal(f.writes.length,0);assert.match(f.el('cloud-sync-status').textContent,/Local journal changed/);
  f=fixture({owner:A.id,rows:{[A.id]:{journal:J,updated_at:'cloud-1'}}});await f.app.init();
  assert.match(f.data.get('macrofit_cloud_baseline_'+A.id),/^sha256:[a-f0-9]{64}$/);
  console.log('PASS: unowned no automatic upload, explicit ownership, switch blocked, decline preserved, same-account upload, sign-out preservation, fresh device download, stale completion ignored, explicit remote backup.');
})().catch(e=>{console.error(e);process.exitCode=1});
