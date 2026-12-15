// Run with node; exercise the shipped handlers without Android or a VPN hub.
const assert = require('node:assert/strict'), vm = require('node:vm');
const html = require('node:fs').readFileSync(require('node:path').join(__dirname, '../app/src/main/res/raw/web.html'), 'utf8');
const script = html.split('<script>')[1].split('</script>')[0].replace(/{{(.*?)}}/g, (_, k) => ({left:300,state_num:0,sec_num:1,ro_num:0,revision:7}[k] ?? k));
const nodes = {}, calls = [], alerts = []; let reloads = 0, approve = false;
function el() { return {value:'', innerHTML:'',style:{}, elements:[],appendChild(){},setAttribute(k,v){this[k]=v},getAttribute(k){return this[k]},getElementsByTagName(){return [el()]}}; }
const get = id => nodes[id] ||= el();
const document = {getElementById:get, getElementsByName:()=>[], querySelector:get, createElement:el, body:el()};
get('profile').name='profile'; get('profile').value='p2'; get('revision').name='revision'; get('revision').value='7';
get('server').name='server'; get('f').elements=['profile','revision','server'].map(get);
get('f').reset=()=>{get('server').value='stored'};
class X {open(method,path){this.path=path} setRequestHeader(){} send(body){calls.push(this);this.body=body} reply(status,body){Object.assign(this,{status,responseText:body,readyState:4});this.onreadystatechange()}}
vm.runInNewContext(script,{document,window:{addEventListener(){},scrollTo(){}},location:{reload(){reloads++}},alert:x=>alerts.push(x),confirm:()=>approve,XMLHttpRequest:X,setInterval(){},setTimeout(){}});
get('home_edit').onclick(); get('server').value='draft.invalid'; get('goext').onclick(); get('back').onclick();
assert.equal(get('p-main').className,'','Extended Back returns to editor'); assert.equal(get('server').value,'draft.invalid');
get('back').onclick(); assert.equal(get('server').value,'stored','Back discards draft');
get('home_conn').onclick(); const cmd=calls.at(-1); assert.equal(cmd.path.split('/').pop(),'connect');
assert.deepEqual(Object.fromEntries(new URLSearchParams(cmd.body)),{profile:'p2',revision:'7'});
assert.equal(get('home_conn').disabled,true); get('home_conn').onclick(); assert.equal(calls.at(-1),cmd);
const state=calls[0]; state.reply(200,JSON.stringify({s:2,liveId:'p1',ip:'other',gw:'other'})); assert.equal(get('home_conn').disabled,true); assert.equal(get('conn')['data-on'],'0'); assert(!get('hi_gw').innerHTML.includes('other'));
cmd.reply(403,''); assert(alerts.length); assert.equal(get('home_conn').disabled,false);
const challenge = JSON.stringify({ok:false,replace:'p1',err:'Switch profiles?'});
get('home_conn').onclick(); const declined=calls.at(-1); declined.reply(409,challenge); assert.equal(calls.at(-1),declined);
approve=true; get('home_conn').onclick(); calls.at(-1).reply(409,challenge);
const replacement=calls.at(-1); assert.deepEqual(Object.fromEntries(new URLSearchParams(replacement.body)),{profile:'p2',revision:'7',replace:'p1'});
replacement.reply(409,challenge); assert.equal(calls.at(-1),replacement,'never auto-retry a stale approval');
for (const [status,body] of [[200,''],[200,'{}'],[409,'{"ok":true}'],[410,'expired']]) { const n=alerts.length;get('save').onclick();calls.at(-1).reply(status,body);assert.equal(alerts.length,n+1); assert.equal(reloads,0); }
assert(get('keyFile').disabled && get('certFile').disabled,'password opt-in does not allow PEM');
console.log('QR transaction handlers: PASS');
