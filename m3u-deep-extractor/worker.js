const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type"
};
const MAX_PLAYLIST_BYTES = 5 * 1024 * 1024;
const MAX_CHANNELS = 1000;
const MAX_DEPTH = 4;
const TIMEOUT_MS = 12000;

function response(data, status=200) {
  return new Response(JSON.stringify(data), {status, headers:{...CORS,"Content-Type":"application/json; charset=utf-8","Cache-Control":"no-store"}});
}
function validHttpUrl(value) {
  try { const u=new URL(value); return (u.protocol==="http:"||u.protocol==="https:") && !u.username && !u.password; }
  catch { return false; }
}
function absoluteUrl(value, base) { try { return new URL(value,base).href; } catch { return null; } }
function parseM3U(text, base) {
  const lines=text.replace(/^\uFEFF/,"").split(/\r?\n/);
  const out=[]; let extinf="";
  for (const raw of lines) {
    const line=raw.trim(); if(!line) continue;
    if(line.startsWith("#EXTINF")) { extinf=line; continue; }
    if(line.startsWith("#")) continue;
    const url=absoluteUrl(line,base);
    if(url && validHttpUrl(url)) {
      let name="Unnamed channel";
      if(extinf) { const comma=extinf.lastIndexOf(","); if(comma>=0) name=extinf.slice(comma+1).trim()||name; }
      out.push({name,url,extinf}); extinf="";
      if(out.length>=MAX_CHANNELS) break;
    }
  }
  return out;
}
function looksLikePlaylist(text, contentType, url) {
  return /mpegurl|x-mpegurl/i.test(contentType) || /^\s*#EXTM3U/m.test(text.slice(0,4096)) || /\.m3u8?(?:[?#]|$)/i.test(url);
}
async function fetchText(url) {
  const controller=new AbortController(), timer=setTimeout(()=>controller.abort(),TIMEOUT_MS);
  try {
    const r=await fetch(url,{redirect:"follow",signal:controller.signal,headers:{"User-Agent":"PlayON-M3U-Extractor/1.0","Accept":"application/vnd.apple.mpegurl,audio/*,video/*,application/octet-stream,*/*","Range":"bytes=0-5242879"}});
    if(!r.ok && r.status!==206) throw new Error(`HTTP ${r.status}`);
    const finalUrl=r.url||url, type=r.headers.get("content-type")||"";
    const buf=await r.arrayBuffer();
    if(buf.byteLength>MAX_PLAYLIST_BYTES) throw new Error("Playlist exceeds 5 MB limit");
    const text=new TextDecoder("utf-8",{fatal:false}).decode(buf);
    return {text,finalUrl,type,status:r.status};
  } finally { clearTimeout(timer); }
}
async function resolveChannel(channel, depth=0, seen=new Set()) {
  let current=channel.url;
  if(depth>MAX_DEPTH) return {...channel,ok:false,note:"Nested playlist depth limit reached"};
  if(seen.has(current)) return {...channel,ok:false,note:"Playlist redirect loop detected"};
  seen.add(current);
  try {
    const got=await fetchText(current);
    if(!looksLikePlaylist(got.text,got.type,got.finalUrl)) return {...channel,url:got.finalUrl,ok:true,note:got.finalUrl!==channel.url?"HTTP redirect resolved":"Direct stream URL"};
    const nested=parseM3U(got.text,got.finalUrl);
    if(!nested.length) return {...channel,url:got.finalUrl,ok:true,note:"HLS media playlist (segments retained inside playlist)"};
    const isMaster=/^#EXT-X-STREAM-INF/m.test(got.text);
    if(isMaster) {
      const variants=[]; const lines=got.text.split(/\r?\n/);
      for(let i=0;i<lines.length;i++){
        const m=lines[i].match(/^#EXT-X-STREAM-INF:.*BANDWIDTH=(\d+)/);
        if(m){let j=i+1;while(j<lines.length&&!lines[j].trim())j++;if(lines[j]&&!lines[j].trim().startsWith("#"))variants.push({url:absoluteUrl(lines[j].trim(),got.finalUrl),bw:Number(m[1])});}
      }
      variants.sort((a,b)=>b.bw-a.bw);
      if(variants.length) return resolveChannel({...channel,url:variants[0].url},depth+1,seen);
    }
    return {...channel,url:got.finalUrl,ok:true,note:"Nested playlist resolved; playlist URL retained"};
  } catch(e) {
    return {...channel,ok:false,note:e.name==="AbortError"?"Request timed out":String(e.message||e)};
  }
}
export default {
 async fetch(request) {
  if(request.method==="OPTIONS") return new Response(null,{headers:CORS});
  const u=new URL(request.url);
  if(u.pathname!=="/extract") return response({error:"Use /extract?url=PLAYLIST_URL"},404);
  const source=u.searchParams.get("url");
  if(!source||!validHttpUrl(source)) return response({error:"A valid public HTTP(S) playlist URL is required"},400);
  try {
    const first=await fetchText(source);
    const channels=parseM3U(first.text,first.finalUrl);
    if(!channels.length) return response({error:"No EXTINF channel entries found. The source may not be a plain M3U playlist."},422);
    const items=[];
    for(let i=0;i<channels.length;i+=8) items.push(...await Promise.all(channels.slice(i,i+8).map(c=>resolveChannel(c))));
    return response({source:first.finalUrl,total:items.length,items});
  } catch(e) {
    return response({error:e.name==="AbortError"?"Source request timed out":String(e.message||e)},502);
  }
 }
};