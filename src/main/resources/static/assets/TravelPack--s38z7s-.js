import{E as R}from"./element-plus-CrNAFmSw.js";import{_ as Y,n as Z}from"./index-Bjuad8Zx.js";import{j as G}from"./familyExt-7UqnQb0H.js";import{e as J,m as K,M as d,P as l,a0 as S,W as V,u as Q,X as ll,S as T,F as m,$ as a,_ as p,ae as y,Z as H,c as v,aj as B,l as q,ak as el,L as i,O as tl}from"./vue-Q-IvORPk.js";const sl={class:"page travel-page"},nl={class:"page-header no-print"},al={class:"actions"},ol={key:0,class:"empty-state"},il={class:"pack-top"},dl={class:"pack-sub"},rl={class:"qr-box"},ul=["src"],pl={key:1,class:"qr-fallback"},vl={class:"block"},cl={class:"info-grid"},bl={class:"wide"},gl={class:"block"},ml={class:"info-grid"},fl={class:"block"},xl={key:0,class:"med-table"},hl={key:1,class:"block-empty"},yl={class:"block"},kl={class:"adherence"},$l={class:"block"},wl={key:0,class:"vital-row"},_l={key:1,class:"block-empty"},zl={class:"block"},Fl={key:0,class:"alert-list"},Tl={class:"alert-time"},ql={key:1,class:"block-empty"},Ul={class:"block"},jl={key:0,class:"info-grid"},Dl={class:"wide"},Al={key:1,class:"block-empty"},Cl={class:"block"},Nl={key:0,class:"contact-row"},Pl={key:0},Sl={key:1,class:"block-empty"},Vl={key:1,class:"empty-state"},Bl={key:2,class:"empty-state"},El={__name:"TravelPack",setup(Il){const{elders:L,activeElderId:f,setActiveElder:O}=Z(),b=q(!1),o=q(null),U=q(!1),E=v({get:()=>f.value?String(f.value):"",set:t=>O(Number(t))}),I=v(()=>L.value.map(t=>({id:String(t.id),label:t.name||`老人${t.id}`}))),x=v(()=>{var t;return!!((t=o.value)!=null&&t.elder)}),u=v(()=>{var t;return((t=o.value)==null?void 0:t.adherence7d)||{}}),g=v(()=>{var t;return((t=o.value)==null?void 0:t.plans)||[]}),j=v(()=>{var t;return((t=o.value)==null?void 0:t.contacts)||[]}),D=v(()=>{var t;return((t=o.value)==null?void 0:t.latestVitals)||[]}),A=v(()=>{var t;return((t=o.value)==null?void 0:t.recentAlerts)||{count:0,items:[]}}),M=v(()=>{if(!x.value)return"";const t=o.value.clinical||{};return["银铃药守 · 就医摘要",`姓名：${o.value.elder.name||""}`,`年龄：${o.value.elder.age??"—"}`,`过敏：${t.allergies||"未记录"}`,`诊断：${t.diagnoses||"未记录"}`,`在服：${g.value.map(r=>r.medicineName).join("、")||"无"}`].join(`
`)}),k=v(()=>M.value?`https://api.qrserver.com/v1/create-qr-code/?size=140x140&margin=4&data=${encodeURIComponent(M.value)}`:"");function W(t){return t==null?"muted":t>=90?"good":t>=70?"warn":"bad"}let $=0;const w=q(!1);async function C(){const t=f.value,e=++$;if(!t){o.value=null,b.value=!1,w.value=!1;return}b.value=!0,w.value=!1,U.value=!1,o.value=null;try{const r=await G(t);if(e!==$)return;o.value=r}catch(r){if(e!==$)return;o.value=null,w.value=!0,R.error((r==null?void 0:r.friendlyMessage)||"就医摘要加载失败")}finally{e===$&&(b.value=!1)}}function n(t){return String(t??"").replace(/&/g,"&amp;").replace(/</g,"&lt;").replace(/>/g,"&gt;").replace(/"/g,"&quot;")}function X(){if(!x.value)return;const t=o.value,e=t.clinical||{},r=t.nextFollowUp,N=g.value.map(s=>`
    <tr>
      <td>${n(s.remindTime||"—")}</td>
      <td>${n(s.medicineName)}</td>
      <td>${n(s.dosage||"—")}</td>
      <td>${n(s.remark||"")}</td>
    </tr>`).join(""),_=j.value.map(s=>`
    <div class="contact">
      <b>${n(s.name)}</b>
      <span>${n(s.relation||"家属")}</span>
      <span>${n(s.phone||"未填写电话")}</span>
      ${s.onDuty?"<em>当前值班</em>":""}
    </div>`).join("")||"<p>未设置紧急联系人</p>",P=D.value.map(s=>`
    <span class="vital ${n(s.level)}">${n(s.typeText)}：${n(s.text)}
      <small>${n(s.levelText)} · ${n(s.measuredAt)}</small></span>`).join("")||"<p>暂无体征记录</p>",z=A.value.items.map(s=>`
    <li>${n(s.time)} ${n(s.text)}</li>`).join("")||"<li>近 7 天没有需关注的用药记录</li>",F=`<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8" />
<title>就医随身包 · ${n(t.elder.name)}</title>
<style>
  * { box-sizing: border-box; }
  body { margin: 0; padding: 28px 34px; font-family: "Microsoft YaHei", "PingFang SC", sans-serif; color: #1f2f2b; background: #fff; }
  h1 { margin: 0; font-size: 22px; letter-spacing: 1px; }
  .sub { margin: 4px 0 0; font-size: 11px; color: #6b7a75; }
  .top { display: flex; justify-content: space-between; align-items: flex-start; gap: 20px; border-bottom: 2px solid #0f766e; padding-bottom: 12px; }
  .qr { text-align: center; font-size: 9px; color: #7b8c87; }
  .qr img { display: block; width: 110px; height: 110px; }
  section { margin-top: 16px; page-break-inside: avoid; }
  h2 { margin: 0 0 6px; font-size: 13px; color: #0f766e; letter-spacing: .5px; }
  .grid { display: grid; grid-template-columns: 1fr 1fr; gap: 4px 24px; font-size: 12px; }
  .grid b { color: #5c6f6a; font-weight: 500; }
  .alert { color: #b91c1c; font-weight: 600; }
  table { width: 100%; border-collapse: collapse; font-size: 12px; }
  th, td { padding: 6px 8px; border-bottom: 1px solid #e3ebe8; text-align: left; }
  th { background: #f5faf8; color: #5c6f6a; font-weight: 600; }
  .stats { display: flex; gap: 18px; font-size: 12px; }
  .stats b { font-size: 18px; }
  .vitals { display: flex; flex-wrap: wrap; gap: 8px; }
  .vital { padding: 5px 10px; border: 1px solid #dbe7e3; border-radius: 8px; font-size: 12px; }
  .vital small { display: block; color: #7b8c87; font-size: 9px; }
  .vital.high { border-color: #f0b8a6; color: #b45309; }
  .vital.low { border-color: #b8d4ee; color: #1d6fb8; }
  ul { margin: 4px 0; padding-left: 18px; font-size: 12px; line-height: 1.7; }
  .contact { display: flex; gap: 12px; font-size: 12px; padding: 4px 0; }
  .contact em { color: #0f766e; font-style: normal; font-size: 10px; }
  .foot { margin-top: 18px; padding-top: 10px; border-top: 1px solid #e3ebe8; font-size: 10px; color: #8a9a95; line-height: 1.7; }
  @page { size: A4; margin: 12mm; }
</style></head>
<body>
  <div class="top">
    <div>
      <h1>就医随身包</h1>
      <p class="sub">银铃药守 · 家属整理 · 生成于 ${n(t.generatedAt)} · 本页不替代医院病历与医嘱</p>
    </div>
    <div class="qr">
      ${k.value?`<img src="${n(k.value)}" alt="就医摘要二维码" />`:""}
      <div>扫码查看摘要</div>
    </div>
  </div>

  <section>
    <h2>基本信息</h2>
    <div class="grid">
      <div><b>姓名</b> ${n(t.elder.name)}</div>
      <div><b>年龄</b> ${n(t.elder.age??"—")}</div>
      <div><b>联系电话</b> ${n(t.elder.phone||"—")}</div>
      <div><b>所属社区</b> ${n(t.elder.community||"—")}</div>
      <div><b>住址</b> ${n(t.elder.homeAddress||"—")}</div>
    </div>
  </section>

  <section>
    <h2>过敏史与主要诊断</h2>
    <div class="grid">
      <div><b>过敏史</b> <span class="${e.allergies?"alert":""}">${n(e.allergies||"未记录")}</span></div>
      <div><b>主要诊断</b> ${n(e.diagnoses||"未记录")}</div>
    </div>
  </section>

  <section>
    <h2>当前在服用药（${g.value.length} 种）</h2>
    ${g.value.length?`<table><thead><tr><th>时间</th><th>药品</th><th>剂量</th><th>备注</th></tr></thead><tbody>${N}</tbody></table>`:"<p>当前没有启用中的用药计划</p>"}
  </section>

  <section>
    <h2>近 7 天用药情况</h2>
    <div class="stats">
      <span>应服 <b>${n(u.value.due??0)}</b> 次</span>
      <span>已服 <b>${n(u.value.taken??0)}</b> 次</span>
      <span>漏服 <b>${n(u.value.missed??0)}</b> 次</span>
      <span>依从率 <b>${u.value.rate===null||u.value.rate===void 0?"—":n(u.value.rate)+"%"}</b></span>
    </div>
  </section>

  <section>
    <h2>最近体征</h2>
    <div class="vitals">${P}</div>
  </section>

  <section>
    <h2>近期需关注记录</h2>
    <ul>${z}</ul>
  </section>

  <section>
    <h2>下次复诊</h2>
    ${r?`<div class="grid">
          <div><b>日期</b> ${n(r.visitDate)} ${n(r.visitTime||"")}</div>
          <div><b>医院</b> ${n([r.hospital,r.department].filter(Boolean).join(" · ")||"—")}</div>
          <div><b>目的</b> ${n(r.purpose||"—")}</div>
          <div><b>检查</b> ${n(r.checkItems||"—")}</div>
          <div><b>准备</b> ${n(r.preparations||"—")}</div>
        </div>`:"<p>暂无待复诊安排</p>"}
  </section>

  <section>
    <h2>紧急联系人</h2>
    ${_}
  </section>

  <p class="foot">
    本页由家属根据系统记录整理，用药与诊断以医生现场判断为准。
    如老人出现胸痛、呼吸困难、意识不清或跌倒受伤，请立即拨打 120。
  </p>
</body></html>`,c=window.open("","_blank","width=900,height=1100");if(!c){R.warning("浏览器拦截了打印窗口，请允许弹窗后重试");return}c.document.write(F),c.document.close(),setTimeout(()=>{try{c.focus(),c.print()}catch{}},500)}return J(f,C),K(C),(t,e)=>{var z,F,c;const r=B("el-option"),N=B("el-select"),_=B("el-button"),P=el("loading");return i(),d("div",sl,[l("div",nl,[e[4]||(e[4]=l("div",null,[l("h2",null,"就医随身包"),l("p",{class:"sub"}," 老人独自就诊时，医生最需要的一页信息：过敏史、在服用药、近 7 天依从率、最近体征与下次复诊准备。 可打印或另存 PDF 带去诊室，二维码里是同一份摘要。 ")],-1)),l("div",al,[S(N,{modelValue:E.value,"onUpdate:modelValue":e[0]||(e[0]=s=>E.value=s),placeholder:"选择老人",style:{width:"150px"},disabled:!I.value.length},{default:V(()=>[(i(!0),d(m,null,y(I.value,s=>(i(),tl(r,{key:s.id,label:s.label,value:s.id},null,8,["label","value"]))),128))]),_:1},8,["modelValue","disabled"]),S(_,{loading:b.value,onClick:C},{default:V(()=>[...e[2]||(e[2]=[p("刷新",-1)])]),_:1},8,["loading"]),S(_,{type:"primary",disabled:!x.value,onClick:X},{default:V(()=>[...e[3]||(e[3]=[p("打印 / 另存 PDF",-1)])]),_:1},8,["disabled"])])]),Q(f)?ll((i(),d("div",{key:1,class:T(["pack",{ready:x.value}])},[x.value?(i(),d(m,{key:0},[l("div",il,[l("div",null,[e[5]||(e[5]=l("h1",null,"就医随身包",-1)),l("p",dl," 银铃药守 · 家属整理 · 生成于 "+a(o.value.generatedAt)+" · 本页不替代医院病历与医嘱 ",1)]),l("div",rl,[k.value&&!U.value?(i(),d("img",{key:0,src:k.value,alt:"就医摘要二维码",onError:e[1]||(e[1]=s=>U.value=!0)},null,40,ul)):(i(),d("div",pl,"二维码需联网生成")),e[6]||(e[6]=l("span",null,"扫码查看摘要",-1))])]),l("section",vl,[e[12]||(e[12]=l("h3",null,"基本信息",-1)),l("div",cl,[l("div",null,[e[7]||(e[7]=l("span",null,"姓名",-1)),l("b",null,a(o.value.elder.name),1)]),l("div",null,[e[8]||(e[8]=l("span",null,"年龄",-1)),l("b",null,a(o.value.elder.age??"—"),1)]),l("div",null,[e[9]||(e[9]=l("span",null,"联系电话",-1)),l("b",null,a(o.value.elder.phone||"—"),1)]),l("div",null,[e[10]||(e[10]=l("span",null,"所属社区",-1)),l("b",null,a(o.value.elder.community||"—"),1)]),l("div",bl,[e[11]||(e[11]=l("span",null,"住址",-1)),l("b",null,a(o.value.elder.homeAddress||"—"),1)])])]),l("section",gl,[e[15]||(e[15]=l("h3",null,"过敏史与主要诊断",-1)),l("div",ml,[l("div",null,[e[13]||(e[13]=l("span",null,"过敏史",-1)),l("b",{class:T({danger:(z=o.value.clinical)==null?void 0:z.allergies})},a(((F=o.value.clinical)==null?void 0:F.allergies)||"未记录"),3)]),l("div",null,[e[14]||(e[14]=l("span",null,"主要诊断",-1)),l("b",null,a(((c=o.value.clinical)==null?void 0:c.diagnoses)||"未记录"),1)])])]),l("section",fl,[l("h3",null,[e[16]||(e[16]=p("当前在服用药 ",-1)),l("em",null,a(g.value.length)+" 种",1)]),g.value.length?(i(),d("table",xl,[e[17]||(e[17]=l("thead",null,[l("tr",null,[l("th",null,"时间"),l("th",null,"药品"),l("th",null,"剂量"),l("th",null,"备注")])],-1)),l("tbody",null,[(i(!0),d(m,null,y(g.value,(s,h)=>(i(),d("tr",{key:h},[l("td",null,a(s.remindTime||"—"),1),l("td",null,a(s.medicineName),1),l("td",null,a(s.dosage||"—"),1),l("td",null,a(s.remark||""),1)]))),128))])])):(i(),d("p",hl,"当前没有启用中的用药计划。"))]),l("section",yl,[e[25]||(e[25]=l("h3",null,"近 7 天用药情况",-1)),l("div",kl,[l("span",null,[e[18]||(e[18]=p("应服 ",-1)),l("b",null,a(u.value.due??0),1),e[19]||(e[19]=p(" 次",-1))]),l("span",null,[e[20]||(e[20]=p("已服 ",-1)),l("b",null,a(u.value.taken??0),1),e[21]||(e[21]=p(" 次",-1))]),l("span",null,[e[22]||(e[22]=p("漏服 ",-1)),l("b",null,a(u.value.missed??0),1),e[23]||(e[23]=p(" 次",-1))]),l("span",{class:T(["rate",W(u.value.rate)])},[e[24]||(e[24]=p(" 依从率 ",-1)),l("b",null,a(u.value.rate===null||u.value.rate===void 0?"—":u.value.rate+"%"),1)],2)])]),l("section",$l,[e[26]||(e[26]=l("h3",null,"最近体征",-1)),D.value.length?(i(),d("div",wl,[(i(!0),d(m,null,y(D.value,s=>(i(),d("span",{key:s.type,class:T(["vital-chip",s.level])},[p(a(s.typeText)+"："+a(s.text)+" ",1),l("small",null,a(s.levelText)+" · "+a(s.measuredAt),1)],2))),128))])):(i(),d("p",_l,"暂无体征记录。"))]),l("section",zl,[e[27]||(e[27]=l("h3",null,"近期需关注记录",-1)),A.value.items.length?(i(),d("ul",Fl,[(i(!0),d(m,null,y(A.value.items,(s,h)=>(i(),d("li",{key:h},[l("span",Tl,a(s.time),1),p(a(s.text),1)]))),128))])):(i(),d("p",ql,"近 7 天没有需关注的用药记录。"))]),l("section",Ul,[e[33]||(e[33]=l("h3",null,"下次复诊",-1)),o.value.nextFollowUp?(i(),d("div",jl,[l("div",null,[e[28]||(e[28]=l("span",null,"日期",-1)),l("b",null,a(o.value.nextFollowUp.visitDate)+" "+a(o.value.nextFollowUp.visitTime||""),1)]),l("div",null,[e[29]||(e[29]=l("span",null,"医院",-1)),l("b",null,a([o.value.nextFollowUp.hospital,o.value.nextFollowUp.department].filter(Boolean).join(" · ")||"—"),1)]),l("div",null,[e[30]||(e[30]=l("span",null,"目的",-1)),l("b",null,a(o.value.nextFollowUp.purpose||"—"),1)]),l("div",null,[e[31]||(e[31]=l("span",null,"检查",-1)),l("b",null,a(o.value.nextFollowUp.checkItems||"—"),1)]),l("div",Dl,[e[32]||(e[32]=l("span",null,"准备",-1)),l("b",null,a(o.value.nextFollowUp.preparations||"—"),1)])])):(i(),d("p",Al,"暂无待复诊安排。"))]),l("section",Cl,[e[34]||(e[34]=l("h3",null,"紧急联系人",-1)),j.value.length?(i(),d("div",Nl,[(i(!0),d(m,null,y(j.value,(s,h)=>(i(),d("span",{key:h,class:"contact-chip"},[l("b",null,a(s.name),1),l("em",null,a(s.relation||"家属"),1),l("span",null,a(s.phone||"未填写电话"),1),s.onDuty?(i(),d("i",Pl,"值班")):H("",!0)]))),128))])):(i(),d("p",Sl,"还没有设置紧急联系人。"))]),e[35]||(e[35]=l("p",{class:"pack-foot"}," 本页由家属根据系统记录整理，用药与诊断以医生现场判断为准。如老人出现胸痛、呼吸困难、意识不清或跌倒受伤，请立即拨打 120。 ",-1))],64)):!b.value&&w.value?(i(),d("div",Vl," 就医摘要加载失败，请点击右上角「刷新」重试。 ")):b.value?H("",!0):(i(),d("div",Bl,"暂时没有可生成的摘要，先完善用药计划或体征记录。"))],2)),[[P,b.value]]):(i(),d("div",ol,"还没有绑定老人，先完成老人绑定。"))])}}},Ol=Y(El,[["__scopeId","data-v-db7ca0bc"]]);export{Ol as default};
