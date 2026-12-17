const {chromium}=require('playwright');const fs=require('fs');
(async()=>{const b=await chromium.launch();
for(const [board,ppm] of [['nova-core',16],['video-card',28]]){
 for(const L of ['F.Cu','F.Mask','F.SilkS','B.Cu','B.Mask','B.SilkS','Edge.Cuts']){
  const svg=fs.readFileSync(`${board}-${L}.svg`,'utf8');
  const m=svg.match(/viewBox="0.0000 0.0000 ([\d.]+) ([\d.]+)"/);const w=Math.round(m[1]*ppm),h=Math.round(m[2]*ppm);
  const p=await b.newPage({viewport:{width:w,height:h}});
  await p.setContent(`<style>html,body{margin:0;background:transparent}svg{width:${w}px;height:${h}px;display:block}</style>`+svg.replace(/<\?xml[^>]*>|<!DOCTYPE[^>]*>/g,'').replace(/width="[\d.]+mm" height="[\d.]+mm"/,''));
  await p.screenshot({path:`${board}-${L}.png`,omitBackground:true});await p.close();console.log(board,L,w,h);
 }}
await b.close()})();
