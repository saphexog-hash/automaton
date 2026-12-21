/**
 * Owner dashboard: a single static page. All dynamic data is inserted with textContent
 * (never innerHTML), so ledger text cannot inject script.
 */
export const DASHBOARD_HTML = `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Owner finance dashboard</title>
<style>
:root{color-scheme:dark;--bg:#0f1115;--card:#171a21;--line:#262b36;--fg:#e6e9ef;--mut:#8b93a4;--ok:#3ecf8e;--bad:#ef5b5b;--warn:#f0b429;--acc:#6e8bff}
*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--fg);font:14px/1.45 system-ui,sans-serif}
header{display:flex;gap:12px;align-items:center;justify-content:space-between;padding:14px 20px;border-bottom:1px solid var(--line)}
h1{font-size:16px;margin:0}h2{font-size:13px;text-transform:uppercase;letter-spacing:.06em;color:var(--mut);margin:24px 0 8px}
main{max-width:1180px;margin:0 auto;padding:0 20px 60px}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(210px,1fr));gap:10px}
.card{background:var(--card);border:1px solid var(--line);border-radius:8px;padding:12px}
.card .l{color:var(--mut);font-size:12px}.card .v{font-size:20px;font-variant-numeric:tabular-nums;margin-top:2px}
table{width:100%;border-collapse:collapse;background:var(--card);border:1px solid var(--line);border-radius:8px;overflow:hidden}
th,td{text-align:left;padding:6px 10px;border-bottom:1px solid var(--line);font-size:12.5px;word-break:break-all}th{color:var(--mut);font-weight:500}
button,input,select{font:inherit;color:var(--fg);background:#0c0e12;border:1px solid var(--line);border-radius:6px;padding:6px 10px}
button{cursor:pointer;background:var(--acc);border-color:var(--acc);color:#fff}button.sec{background:transparent;color:var(--fg);border-color:var(--line)}button.danger{background:var(--bad);border-color:var(--bad)}
.row{display:flex;flex-wrap:wrap;gap:8px;align-items:center;margin:6px 0}.row label{color:var(--mut);font-size:12px}
.pill{padding:2px 8px;border-radius:99px;font-size:12px;border:1px solid var(--line)}.ok{color:var(--ok)}.bad{color:var(--bad)}.warn{color:var(--warn)}
a{color:var(--acc)}#login{max-width:360px;margin:15vh auto;padding:20px}#msg{min-height:20px}
</style></head><body>
<div id="login" class="card" hidden><h1>Owner sign-in</h1><p class="l" style="color:var(--mut)">Enter OWNER_DASHBOARD_TOKEN.</p>
<div class="row"><input id="tok" type="password" autocomplete="current-password" style="flex:1"><button id="go">Sign in</button></div><div id="lmsg" class="bad"></div></div>
<div id="app" hidden>
<header><h1>Owner finance dashboard</h1><div class="row" style="margin:0"><span id="net" class="pill"></span><span id="status" class="pill"></span><button class="sec" id="out">Sign out</button></div></header>
<main>
<div id="msg"></div>
<h2>Money</h2><div class="grid" id="kpis"></div>
<h2>Agent</h2><div class="grid" id="agent"></div>
<h2>Controls</h2>
<div class="card">
<div class="row"><label>Owner token (needed to confirm sensitive changes)</label><input id="step" type="password" autocomplete="off"></div>
<div class="row"><button id="pause" class="sec">Pause all financial operations</button><button id="resume">Resume</button>
<button id="estop" class="danger">Emergency stop</button><button id="eclear" class="sec">Clear emergency stop</button></div>
<div class="row"><label><input type="checkbox" id="auto"> Automatic payouts</label><button id="saveauto">Apply</button></div>
<div class="row"><label>Owner %</label><input id="alloc" size="4"><label>Min payout (USDC)</label><input id="minp" size="6"><label>Max single</label><input id="maxp" size="6"><label>Daily limit</label><input id="dayp" size="6"><label>Min operating balance</label><input id="mino" size="6"><button id="savelim">Save limits</button></div>
<div class="row"><label>Payout destination</label><input id="dest" size="46" placeholder="0x..."><button id="savedest">Request change</button><button id="candest" class="sec">Cancel pending</button></div>
<div id="destinfo" class="l" style="color:var(--mut)"></div>
</div>
<h2>Payouts</h2><table id="payouts"></table>
<h2>Verified incoming USDC</h2><table id="inbound"></table>
<h2>Orders, expenses, refunds, liabilities</h2>
<div class="card"><div class="row"><b>Expense</b><input id="ea" placeholder="USDC" size="7"><input id="ec" placeholder="category" size="10"><input id="ed" placeholder="description" size="24"><button id="addexp">Add</button></div>
<div class="row"><b>Liability</b><input id="la" placeholder="USDC" size="7"><input id="ld" placeholder="description" size="24"><button id="addlia">Add</button></div>
<div class="row"><b>Refund owed</b><input id="ra" placeholder="USDC" size="7"><input id="ro" placeholder="order id" size="14"><button id="addref">Add</button></div>
<div class="row"><b>Order</b><input id="oa" placeholder="USDC" size="7"><input id="od" placeholder="description" size="24"><input id="oc" placeholder="customer 0x (optional)" size="26"><button id="addord">Create</button></div></div>
<table id="orders"></table><table id="expenses" style="margin-top:8px"></table>
<h2>Failed payments</h2><table id="failed"></table>
<h2>Audit log</h2><table id="audit"></table>
</main></div>
<script>
let csrf="",S=null;const $=id=>document.getElementById(id);
const fmt=m=>(m<0?"-":"")+Math.floor(Math.abs(m)/1e6)+"."+String(Math.abs(m)%1e6).padStart(6,"0").slice(0,2)+" USDC";
const fmt6=m=>(m/1e6).toFixed(6);
async function api(path,body){const o={method:body===undefined?"GET":"POST",headers:{}};if(body!==undefined){o.headers["content-type"]="application/json";o.headers["x-csrf-token"]=csrf;o.body=JSON.stringify(body)}
const r=await fetch(path,o);const j=await r.json().catch(()=>({}));if(r.status===401&&path!=="/api/login"){show(false)}if(!r.ok)throw new Error(j.error||("HTTP "+r.status));return j}
function show(a){$("app").hidden=!a;$("login").hidden=a}
function msg(t,bad){const m=$("msg");m.textContent=t||"";m.className=bad?"bad":"ok"}
async function act(path,body,ok){try{await api(path,body);msg(ok||"Done");await load()}catch(e){msg(e.message,true)}}
const step=()=>$("step").value;
function cell(tr,v,link){const td=document.createElement("td");if(link){const a=document.createElement("a");a.href=link;a.target="_blank";a.rel="noopener noreferrer";a.textContent=v;td.appendChild(a)}else td.textContent=v==null?"":String(v);tr.appendChild(td);return td}
function table(id,head,rows){const t=$(id);t.replaceChildren();const h=document.createElement("tr");head.forEach(x=>{const th=document.createElement("th");th.textContent=x;h.appendChild(th)});t.appendChild(h);
rows.forEach(r=>{const tr=document.createElement("tr");r.forEach(c=>{if(c&&typeof c==="object"&&c.btn){const td=document.createElement("td");const b=document.createElement("button");b.className="sec";b.textContent=c.btn;b.onclick=c.fn;td.appendChild(b);tr.appendChild(td)}else if(c&&typeof c==="object"&&c.link)cell(tr,c.text,c.link);else cell(tr,c)});t.appendChild(tr)});if(!rows.length){const tr=document.createElement("tr");cell(tr,"none").colSpan=head.length;t.appendChild(tr)}}
function kpi(id,items){const g=$(id);g.replaceChildren();items.forEach(([l,v,c])=>{const d=document.createElement("div");d.className="card";const a=document.createElement("div");a.className="l";a.textContent=l;const b=document.createElement("div");b.className="v "+(c||"");b.textContent=v;d.append(a,b);g.appendChild(d)})}
const ts=t=>new Date(t).toISOString().replace("T"," ").slice(0,19);
async function load(full=true){const s=await api("/api/state");S=s;csrf=s.csrf;const x=s.summary,st=s.settings;show(true);
$("net").textContent=s.network+" / treasury "+s.treasury;
const stopped=st.emergencyStop,paused=st.paused;$("status").textContent=stopped?"EMERGENCY STOP":paused?"PAUSED":st.autoPayoutEnabled?"auto payouts ON":"auto payouts OFF";$("status").className="pill "+(stopped?"bad":paused?"warn":st.autoPayoutEnabled?"ok":"warn");
kpi("kpis",[["Total revenue (verified, classified)",fmt(x.grossRevenueMicro)],["Verified USDC received (all)",fmt(x.verifiedUsdcReceivedMicro)],["Unclassified inbound (not profit)",fmt(x.unclassifiedMicro),x.unclassifiedMicro?"warn":""],["Operating expenses",fmt(x.expensesMicro)],["Refunds paid",fmt(x.refundsMicro)],["Open liabilities",fmt(x.openLiabilitiesMicro)],["Net profit",fmt(x.netProfitMicro)],["Owner profit balance (distributable)",fmt(x.distributableMicro),"ok"],["Business reserve",fmt(x.businessReserveMicro)],["Total paid to owner",fmt(x.paidToOwnerMicro)],["Pending payouts",fmt(x.pendingPayoutsMicro)],["Failed payouts",String(x.failedPayoutsCount),x.failedPayoutsCount?"bad":""],["Failed payments",String(x.failedPaymentsCount)],["Audit chain",s.auditChainOk?"intact":"BROKEN",s.auditChainOk?"ok":"bad"],["Last scanned block",String(s.lastScanBlock)]]);
const a=s.agent;kpi("agent",a?[["State",a.state+(a.stale?" (stale)":""),a.stale?"warn":"ok"],["Name",a.name],["Credits",(a.creditsCents/100).toFixed(2)+" USD"],["Turns",String(a.turns)],["Last report",ts(a.receivedAt)]]:[["Agent","no report received yet","warn"]]);
if(full){$("auto").checked=st.autoPayoutEnabled;$("alloc").value=st.ownerAllocationBps/100;$("minp").value=fmt6(st.minPayoutMicro);$("maxp").value=fmt6(st.maxSinglePayoutMicro);$("dayp").value=fmt6(st.dailyPayoutLimitMicro);$("mino").value=fmt6(st.minOperatingBalanceMicro)}
$("destinfo").textContent="Approved: "+(st.approvedDestination||"none")+(st.pendingDestination?"  |  Pending: "+st.pendingDestination+" activates "+ts(st.pendingDestinationActivatesAt)+" (payouts held)":"");
table("payouts",["#","Amount","Status","To","Tx","Created","Error"],s.payouts.map(p=>[p.id,fmt(p.amount_micro),p.status,p.destination,p.tx_hash?{text:p.tx_hash.slice(0,14)+"…",link:s.explorer+"/tx/"+p.tx_hash}:"",ts(p.created_at),p.error||""]));
table("inbound",["#","Amount","Class","From","Order","Tx","Action"],s.inbound.map(i=>[i.id,fmt(i.amount_micro),i.status,i.from_addr,i.order_id||"",{text:i.tx_hash.slice(0,14)+"…",link:s.explorer+"/tx/"+i.tx_hash},i.status==="unclassified"?{btn:"Mark revenue",fn:()=>act("/api/inbound/classify",{id:i.id,status:"revenue"})}:i.status==="revenue"?{btn:"Move to capital",fn:()=>act("/api/inbound/classify",{id:i.id,status:"capital"})}:""]));
table("orders",["Order","Due","Status","Customer","Description"],s.orders.map(o=>[o.id,fmt(o.amount_due_micro),o.status,o.customer_address||"",o.description]));
table("expenses",["#","Amount","Category","Source","Description","Action"],s.expenses.map(e=>[e.id,fmt(e.amount_micro),e.category,e.source,e.description+(e.voided?" (void)":""),e.voided?"":{btn:"Void",fn:()=>act("/api/expenses/void",{id:e.id})}]));
table("failed",["When","Tx","Order","Reason"],s.failedPayments.map(f=>[ts(f.created_at),f.tx_hash||"",f.order_id||"",f.reason]));
table("audit",["When","Actor","Action","Detail"],s.audit.map(r=>[ts(r.ts),r.actor,r.action,r.detail]))}
$("go").onclick=async()=>{try{await api("/api/login",{token:$("tok").value});$("tok").value="";await load()}catch(e){$("lmsg").textContent=e.message}};
$("out").onclick=async()=>{try{await api("/api/logout",{})}catch(e){}show(false)};
$("pause").onclick=()=>act("/api/pause",{},"Paused");$("resume").onclick=()=>act("/api/resume",{stepUpToken:step()},"Resumed");
$("estop").onclick=()=>confirm("Engage emergency stop? This pauses everything and turns automatic payouts off.")&&act("/api/emergency-stop",{},"Emergency stop engaged");
$("eclear").onclick=()=>act("/api/emergency-clear",{stepUpToken:step()},"Emergency stop cleared (still paused, auto payouts off)");
$("saveauto").onclick=()=>act("/api/settings",{patch:{autoPayoutEnabled:$("auto").checked},stepUpToken:step()},"Saved");
$("savelim").onclick=()=>act("/api/settings",{patch:{ownerAllocationBps:Math.round(parseFloat($("alloc").value)*100),minPayoutUsdc:$("minp").value,maxSinglePayoutUsdc:$("maxp").value,dailyPayoutLimitUsdc:$("dayp").value,minOperatingBalanceUsdc:$("mino").value},stepUpToken:step()},"Saved");
$("savedest").onclick=()=>act("/api/destination",{address:$("dest").value.trim(),stepUpToken:step()},"Destination change staged; it activates after the delay");
$("candest").onclick=()=>act("/api/destination/cancel",{},"Cancelled");
$("addexp").onclick=()=>act("/api/expenses",{amountUsdc:$("ea").value,category:$("ec").value,description:$("ed").value});
$("addlia").onclick=()=>act("/api/liabilities",{amountUsdc:$("la").value,description:$("ld").value});
$("addref").onclick=()=>act("/api/refunds",{amountUsdc:$("ra").value,orderId:$("ro").value});
$("addord").onclick=()=>act("/api/orders",{amountUsdc:$("oa").value,description:$("od").value,customerAddress:$("oc").value});
load().catch(()=>show(false));setInterval(()=>{if(!$("app").hidden)load(false).catch(()=>{})},15000);
</script></body></html>`;
