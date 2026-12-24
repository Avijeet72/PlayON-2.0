<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="theme-color" content="#071321">
<title>PlayON Playback Diagnostics</title>
<style>
:root{color-scheme:dark;font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;background:#071321;color:#e8f1fa}
*{box-sizing:border-box}body{margin:0;padding:22px;max-width:980px;margin-inline:auto}
header{display:flex;align-items:center;justify-content:space-between;gap:14px;flex-wrap:wrap;margin-bottom:22px}
h1{font-size:22px;margin:0}p{color:#9fb2c7;line-height:1.5}
.actions{display:flex;gap:8px;flex-wrap:wrap}
button{border:1px solid #29445e;background:#10253a;color:#e8f1fa;padding:10px 14px;border-radius:10px;font-weight:600}
button.primary{background:#087f8c;border-color:#087f8c}
.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(145px,1fr));gap:10px;margin:18px 0}
.card{background:#0d1e30;border:1px solid #1e354c;border-radius:14px;padding:15px}
.label{font-size:12px;color:#9fb2c7}.value{font-size:25px;font-weight:700;margin-top:6px;font-variant-numeric:tabular-nums}
section{background:#0d1e30;border:1px solid #1e354c;border-radius:14px;padding:15px;margin-top:14px}
h2{font-size:16px;margin:0 0 12px}
table{width:100%;border-collapse:collapse;font-size:13px}th,td{text-align:left;padding:9px 6px;border-bottom:1px solid #1e354c;vertical-align:top}
th{color:#9fb2c7;font-weight:600}td{overflow-wrap:anywhere}
.muted{color:#9fb2c7;font-size:12px}.empty{padding:18px;text-align:center;color:#9fb2c7}
@media(max-width:560px){body{padding:15px}.value{font-size:22px}table{font-size:12px}}
</style>
</head>
<body>
<header>
<div><h1>PlayON Playback Diagnostics</h1><p>Local playback measurements from this browser only. No stream URLs are collected.</p></div>
<div class="actions"><button onclick="refreshReport()">Refresh</button><button class="primary" onclick="copyReport()">Copy report</button><button onclick="downloadReport()">Export JSON</button></div>
</header>
<div class="grid">
<div class="card"><div class="label">Successful starts</div><div class="value" id="starts">0</div></div>
<div class="card"><div class="label">Average startup</div><div class="value" id="startup">—</div></div>
<div class="card"><div class="label">Fallback attempts</div><div class="value" id="fallbacks">0</div></div>
<div class="card"><div class="label">Buffer stalls</div><div class="value" id="stalls">0</div></div>
<div class="card"><div class="label">Total stall time</div><div class="value" id="stalltime">0s</div></div>
<div class="card"><div class="label">Quality changes</div><div class="value" id="quality">0</div></div>
</div>
<section><h2>Recent playback events</h2><div id="events" class="empty">No playback diagnostics yet. Open PlayON, play a few channels, then return here and tap Refresh.</div></section>
<section><h2>How to test</h2><p>1. Open PlayON in this same browser and play several channels.</p><p>2. Try changing channels and let at least one channel play for a while.</p><p>3. Return here and tap Refresh, then Copy report to share the measurements.</p><p class="muted">Measurements stay in this browser's local storage. Clearing browser site data will clear them. This page does not test stream availability independently.</p></section>
<script>
const KEY="playon_playback_diagnostics_v1";
function readEvents(){try{const v=JSON.parse(localStorage.getItem(KEY)||"[]");return Array.isArray(v)?v:[]}catch(_){return[]}}
function buildReport(){
 const events=readEvents(),starts=events.filter(x=>x.event==="playback-started"),fallbacks=events.filter(x=>x.event==="fallback"),stalls=events.filter(x=>x.event==="stall-start"),stallEnds=events.filter(x=>x.event==="stall-end"),quality=events.filter(x=>x.event==="quality-change");
 const startup=starts.map(x=>Number(x.startupMs)).filter(Number.isFinite);
 return {generatedAt:new Date().toISOString(),eventCount:events.length,successfulStarts:starts.length,averageStartupMs:startup.length?Math.round(startup.reduce((a,b)=>a+b,0)/startup.length):null,medianStartupMs:startup.length?startup.sort((a,b)=>a-b)[Math.floor(startup.length/2)]:null,fallbackCount:fallbacks.length,stallCount:stalls.length,totalStallMs:stallEnds.reduce((a,x)=>a+(Number(x.durationMs)||0),0),qualityChanges:quality.length,events};
}
function refreshReport(){
 const r=buildReport();
 document.getElementById("starts").textContent=r.successfulStarts;
 document.getElementById("startup").textContent=r.averageStartupMs===null?"—":(r.averageStartupMs/1000).toFixed(2)+"s";
 document.getElementById("fallbacks").textContent=r.fallbackCount;
 document.getElementById("stalls").textContent=r.stallCount;
 document.getElementById("stalltime").textContent=(r.totalStallMs/1000).toFixed(1)+"s";
 document.getElementById("quality").textContent=r.qualityChanges;
 const host=document.getElementById("events");
 const recent=r.events.slice(-30).reverse();
 if(!recent.length){host.className="empty";host.textContent="No playback diagnostics yet. Open PlayON, play a few channels, then return here and tap Refresh.";return}
 host.className="";
 const table=document.createElement("table"),head=document.createElement("tr");
 ["Time","Channel","Event","Details"].forEach(t=>{const th=document.createElement("th");th.textContent=t;head.appendChild(th)});
 const thead=document.createElement("thead");thead.appendChild(head);table.appendChild(thead);
 const tbody=document.createElement("tbody");
 recent.forEach(item=>{const tr=document.createElement("tr");const vals=[new Date(item.at).toLocaleTimeString(),item.channel||"—",item.event||"—",item.startupMs!=null?(item.startupMs/1000).toFixed(2)+"s startup":item.durationMs!=null?(item.durationMs/1000).toFixed(1)+"s":item.level!=null?"Level "+item.level:item.fallbackCount!=null?item.fallbackCount+" fallback(s)":"—"];vals.forEach(v=>{const td=document.createElement("td");td.textContent=String(v);tr.appendChild(td)});tbody.appendChild(tr)});
 table.appendChild(tbody);host.replaceChildren(table);
}
async function copyReport(){const text=JSON.stringify(buildReport(),null,2);try{await navigator.clipboard.writeText(text);alert("Playback report copied.")}catch(_){const box=document.createElement("textarea");box.value=text;document.body.appendChild(box);box.select();document.execCommand("copy");box.remove();alert("Playback report copied.")}}
function downloadReport(){const blob=new Blob([JSON.stringify(buildReport(),null,2)],{type:"application/json"}),url=URL.createObjectURL(blob),a=document.createElement("a");a.href=url;a.download="playon-playback-report.json";a.click();URL.revokeObjectURL(url)}
refreshReport();
</script>
</body>
</html>