<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useElderStore } from '../stores/elder'
import { getTravelPack } from '../api/familyExt'

const { elders, activeElderId, activeElder, setActiveElder } = useElderStore()

const loading = ref(false)
const data = ref(null)
const qrFailed = ref(false)

const selected = computed({
  get: () => (activeElderId.value ? String(activeElderId.value) : ''),
  set: (value) => setActiveElder(Number(value))
})

const elderOptions = computed(() =>
  elders.value.map((elder) => ({ id: String(elder.id), label: elder.name || `老人${elder.id}` }))
)

const hasData = computed(() => Boolean(data.value?.elder))

const adherence = computed(() => data.value?.adherence7d || {})
const plans = computed(() => data.value?.plans || [])
const contacts = computed(() => data.value?.contacts || [])
const vitals = computed(() => data.value?.latestVitals || [])
const alerts = computed(() => data.value?.recentAlerts || { count: 0, items: [] })

/** 二维码只承载一页摘要的关键信息，医生扫码即可看到过敏与用药，不需要公网地址 */
const qrText = computed(() => {
  if (!hasData.value) return ''
  const clinical = data.value.clinical || {}
  const lines = [
    '银铃药守 · 就医摘要',
    `姓名：${data.value.elder.name || ''}`,
    `年龄：${data.value.elder.age ?? '—'}`,
    `过敏：${clinical.allergies || '未记录'}`,
    `诊断：${clinical.diagnoses || '未记录'}`,
    `在服：${plans.value.map((item) => item.medicineName).join('、') || '无'}`
  ]
  return lines.join('\n')
})

const qrUrl = computed(() => {
  if (!qrText.value) return ''
  return `https://api.qrserver.com/v1/create-qr-code/?size=140x140&margin=4&data=${encodeURIComponent(qrText.value)}`
})

function rateTone(rate) {
  if (rate === null || rate === undefined) return 'muted'
  if (rate >= 90) return 'good'
  if (rate >= 70) return 'warn'
  return 'bad'
}

// 快速切换老人时丢弃过期响应，避免上一位老人的摘要显示在新老人名下
let loadSeq = 0
const loadFailed = ref(false)

async function load() {
  const elderId = activeElderId.value
  const seq = ++loadSeq
  if (!elderId) {
    data.value = null
    loading.value = false
    loadFailed.value = false
    return
  }
  loading.value = true
  loadFailed.value = false
  qrFailed.value = false
  // 先清空，加载期间不展示上一位老人的摘要
  data.value = null
  try {
    const result = await getTravelPack(elderId)
    if (seq !== loadSeq) return
    data.value = result
  } catch (error) {
    if (seq !== loadSeq) return
    data.value = null
    loadFailed.value = true
    ElMessage.error(error?.friendlyMessage || '就医摘要加载失败')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function escapeHtml(value) {
  return String(value ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

/** 打印/另存 PDF：新开窗口只放这一页，避免把侧栏和按钮一起打进纸质材料 */
function printPack() {
  if (!hasData.value) return
  const pack = data.value
  const clinical = pack.clinical || {}
  const followUp = pack.nextFollowUp
  const rows = plans.value.map((item) => `
    <tr>
      <td>${escapeHtml(item.remindTime || '—')}</td>
      <td>${escapeHtml(item.medicineName)}</td>
      <td>${escapeHtml(item.dosage || '—')}</td>
      <td>${escapeHtml(item.remark || '')}</td>
    </tr>`).join('')
  const contactRows = contacts.value.map((item) => `
    <div class="contact">
      <b>${escapeHtml(item.name)}</b>
      <span>${escapeHtml(item.relation || '家属')}</span>
      <span>${escapeHtml(item.phone || '未填写电话')}</span>
      ${item.onDuty ? '<em>当前值班</em>' : ''}
    </div>`).join('') || '<p>未设置紧急联系人</p>'
  const vitalRows = vitals.value.map((item) => `
    <span class="vital ${escapeHtml(item.level)}">${escapeHtml(item.typeText)}：${escapeHtml(item.text)}
      <small>${escapeHtml(item.levelText)} · ${escapeHtml(item.measuredAt)}</small></span>`).join('')
    || '<p>暂无体征记录</p>'
  const alertRows = alerts.value.items.map((item) => `
    <li>${escapeHtml(item.time)} ${escapeHtml(item.text)}</li>`).join('')
    || '<li>近 7 天没有需关注的用药记录</li>'

  const html = `<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8" />
<title>就医随身包 · ${escapeHtml(pack.elder.name)}</title>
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
      <p class="sub">银铃药守 · 家属整理 · 生成于 ${escapeHtml(pack.generatedAt)} · 本页不替代医院病历与医嘱</p>
    </div>
    <div class="qr">
      ${qrUrl.value ? `<img src="${escapeHtml(qrUrl.value)}" alt="就医摘要二维码" />` : ''}
      <div>扫码查看摘要</div>
    </div>
  </div>

  <section>
    <h2>基本信息</h2>
    <div class="grid">
      <div><b>姓名</b> ${escapeHtml(pack.elder.name)}</div>
      <div><b>年龄</b> ${escapeHtml(pack.elder.age ?? '—')}</div>
      <div><b>联系电话</b> ${escapeHtml(pack.elder.phone || '—')}</div>
      <div><b>所属社区</b> ${escapeHtml(pack.elder.community || '—')}</div>
      <div><b>住址</b> ${escapeHtml(pack.elder.homeAddress || '—')}</div>
    </div>
  </section>

  <section>
    <h2>过敏史与主要诊断</h2>
    <div class="grid">
      <div><b>过敏史</b> <span class="${clinical.allergies ? 'alert' : ''}">${escapeHtml(clinical.allergies || '未记录')}</span></div>
      <div><b>主要诊断</b> ${escapeHtml(clinical.diagnoses || '未记录')}</div>
    </div>
  </section>

  <section>
    <h2>当前在服用药（${plans.value.length} 种）</h2>
    ${plans.value.length ? `<table><thead><tr><th>时间</th><th>药品</th><th>剂量</th><th>备注</th></tr></thead><tbody>${rows}</tbody></table>` : '<p>当前没有启用中的用药计划</p>'}
  </section>

  <section>
    <h2>近 7 天用药情况</h2>
    <div class="stats">
      <span>应服 <b>${escapeHtml(adherence.value.due ?? 0)}</b> 次</span>
      <span>已服 <b>${escapeHtml(adherence.value.taken ?? 0)}</b> 次</span>
      <span>漏服 <b>${escapeHtml(adherence.value.missed ?? 0)}</b> 次</span>
      <span>依从率 <b>${adherence.value.rate === null || adherence.value.rate === undefined ? '—' : escapeHtml(adherence.value.rate) + '%'}</b></span>
    </div>
  </section>

  <section>
    <h2>最近体征</h2>
    <div class="vitals">${vitalRows}</div>
  </section>

  <section>
    <h2>近期需关注记录</h2>
    <ul>${alertRows}</ul>
  </section>

  <section>
    <h2>下次复诊</h2>
    ${followUp
      ? `<div class="grid">
          <div><b>日期</b> ${escapeHtml(followUp.visitDate)} ${escapeHtml(followUp.visitTime || '')}</div>
          <div><b>医院</b> ${escapeHtml([followUp.hospital, followUp.department].filter(Boolean).join(' · ') || '—')}</div>
          <div><b>目的</b> ${escapeHtml(followUp.purpose || '—')}</div>
          <div><b>检查</b> ${escapeHtml(followUp.checkItems || '—')}</div>
          <div><b>准备</b> ${escapeHtml(followUp.preparations || '—')}</div>
        </div>`
      : '<p>暂无待复诊安排</p>'}
  </section>

  <section>
    <h2>紧急联系人</h2>
    ${contactRows}
  </section>

  <p class="foot">
    本页由家属根据系统记录整理，用药与诊断以医生现场判断为准。
    如老人出现胸痛、呼吸困难、意识不清或跌倒受伤，请立即拨打 120。
  </p>
</body></html>`

  const win = window.open('', '_blank', 'width=900,height=1100')
  if (!win) {
    ElMessage.warning('浏览器拦截了打印窗口，请允许弹窗后重试')
    return
  }
  win.document.write(html)
  win.document.close()
  // 等二维码图片加载完再拉起打印，否则 PDF 里会缺图
  setTimeout(() => {
    try {
      win.focus()
      win.print()
    } catch {
      // 用户已关闭窗口，无需处理
    }
  }, 500)
}

watch(activeElderId, load)
onMounted(load)
</script>

<template>
  <div class="page travel-page">
    <div class="page-header no-print">
      <div>
        <h2>就医随身包</h2>
        <p class="sub">
          老人独自就诊时，医生最需要的一页信息：过敏史、在服用药、近 7 天依从率、最近体征与下次复诊准备。
          可打印或另存 PDF 带去诊室，二维码里是同一份摘要。
        </p>
      </div>
      <div class="actions">
        <el-select v-model="selected" placeholder="选择老人" style="width: 150px" :disabled="!elderOptions.length">
          <el-option v-for="item in elderOptions" :key="item.id" :label="item.label" :value="item.id" />
        </el-select>
        <el-button :loading="loading" @click="load">刷新</el-button>
        <el-button type="primary" :disabled="!hasData" @click="printPack">打印 / 另存 PDF</el-button>
      </div>
    </div>

    <div v-if="!activeElderId" class="empty-state">还没有绑定老人，先完成老人绑定。</div>
    <div v-else v-loading="loading" class="pack" :class="{ ready: hasData }">
      <template v-if="hasData">
        <div class="pack-top">
          <div>
            <h1>就医随身包</h1>
            <p class="pack-sub">
              银铃药守 · 家属整理 · 生成于 {{ data.generatedAt }} · 本页不替代医院病历与医嘱
            </p>
          </div>
          <div class="qr-box">
            <img v-if="qrUrl && !qrFailed" :src="qrUrl" alt="就医摘要二维码" @error="qrFailed = true" />
            <div v-else class="qr-fallback">二维码需联网生成</div>
            <span>扫码查看摘要</span>
          </div>
        </div>

        <section class="block">
          <h3>基本信息</h3>
          <div class="info-grid">
            <div><span>姓名</span><b>{{ data.elder.name }}</b></div>
            <div><span>年龄</span><b>{{ data.elder.age ?? '—' }}</b></div>
            <div><span>联系电话</span><b>{{ data.elder.phone || '—' }}</b></div>
            <div><span>所属社区</span><b>{{ data.elder.community || '—' }}</b></div>
            <div class="wide"><span>住址</span><b>{{ data.elder.homeAddress || '—' }}</b></div>
          </div>
        </section>

        <section class="block">
          <h3>过敏史与主要诊断</h3>
          <div class="info-grid">
            <div>
              <span>过敏史</span>
              <b :class="{ danger: data.clinical?.allergies }">{{ data.clinical?.allergies || '未记录' }}</b>
            </div>
            <div><span>主要诊断</span><b>{{ data.clinical?.diagnoses || '未记录' }}</b></div>
          </div>
        </section>

        <section class="block">
          <h3>当前在服用药 <em>{{ plans.length }} 种</em></h3>
          <table v-if="plans.length" class="med-table">
            <thead>
              <tr><th>时间</th><th>药品</th><th>剂量</th><th>备注</th></tr>
            </thead>
            <tbody>
              <tr v-for="(item, index) in plans" :key="index">
                <td>{{ item.remindTime || '—' }}</td>
                <td>{{ item.medicineName }}</td>
                <td>{{ item.dosage || '—' }}</td>
                <td>{{ item.remark || '' }}</td>
              </tr>
            </tbody>
          </table>
          <p v-else class="block-empty">当前没有启用中的用药计划。</p>
        </section>

        <section class="block">
          <h3>近 7 天用药情况</h3>
          <div class="adherence">
            <span>应服 <b>{{ adherence.due ?? 0 }}</b> 次</span>
            <span>已服 <b>{{ adherence.taken ?? 0 }}</b> 次</span>
            <span>漏服 <b>{{ adherence.missed ?? 0 }}</b> 次</span>
            <span class="rate" :class="rateTone(adherence.rate)">
              依从率
              <b>{{ adherence.rate === null || adherence.rate === undefined ? '—' : adherence.rate + '%' }}</b>
            </span>
          </div>
        </section>

        <section class="block">
          <h3>最近体征</h3>
          <div v-if="vitals.length" class="vital-row">
            <span v-for="item in vitals" :key="item.type" class="vital-chip" :class="item.level">
              {{ item.typeText }}：{{ item.text }}
              <small>{{ item.levelText }} · {{ item.measuredAt }}</small>
            </span>
          </div>
          <p v-else class="block-empty">暂无体征记录。</p>
        </section>

        <section class="block">
          <h3>近期需关注记录</h3>
          <ul v-if="alerts.items.length" class="alert-list">
            <li v-for="(item, index) in alerts.items" :key="index">
              <span class="alert-time">{{ item.time }}</span>{{ item.text }}
            </li>
          </ul>
          <p v-else class="block-empty">近 7 天没有需关注的用药记录。</p>
        </section>

        <section class="block">
          <h3>下次复诊</h3>
          <div v-if="data.nextFollowUp" class="info-grid">
            <div><span>日期</span><b>{{ data.nextFollowUp.visitDate }} {{ data.nextFollowUp.visitTime || '' }}</b></div>
            <div><span>医院</span><b>{{ [data.nextFollowUp.hospital, data.nextFollowUp.department].filter(Boolean).join(' · ') || '—' }}</b></div>
            <div><span>目的</span><b>{{ data.nextFollowUp.purpose || '—' }}</b></div>
            <div><span>检查</span><b>{{ data.nextFollowUp.checkItems || '—' }}</b></div>
            <div class="wide"><span>准备</span><b>{{ data.nextFollowUp.preparations || '—' }}</b></div>
          </div>
          <p v-else class="block-empty">暂无待复诊安排。</p>
        </section>

        <section class="block">
          <h3>紧急联系人</h3>
          <div v-if="contacts.length" class="contact-row">
            <span v-for="(item, index) in contacts" :key="index" class="contact-chip">
              <b>{{ item.name }}</b>
              <em>{{ item.relation || '家属' }}</em>
              <span>{{ item.phone || '未填写电话' }}</span>
              <i v-if="item.onDuty">值班</i>
            </span>
          </div>
          <p v-else class="block-empty">还没有设置紧急联系人。</p>
        </section>

        <p class="pack-foot">
          本页由家属根据系统记录整理，用药与诊断以医生现场判断为准。如老人出现胸痛、呼吸困难、意识不清或跌倒受伤，请立即拨打 120。
        </p>
      </template>

      <div v-else-if="!loading && loadFailed" class="empty-state">
        就医摘要加载失败，请点击右上角「刷新」重试。
      </div>
      <div v-else-if="!loading" class="empty-state">暂时没有可生成的摘要，先完善用药计划或体征记录。</div>
    </div>
  </div>
</template>

<style scoped>
.travel-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.pack {
  max-width: 900px;
  width: 100%;
  margin: 0 auto;
  padding: 26px 32px 22px;
  border: 1px solid var(--app-border, #e3ebe8);
  border-radius: var(--app-radius-lg, 18px);
  background: #fffefb;
  box-shadow: 0 8px 28px rgba(10, 47, 43, 0.05);
}

.pack-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
  padding-bottom: 14px;
  border-bottom: 2px solid var(--app-primary, #0f766e);
}

.pack-top h1 {
  margin: 0;
  font-size: 22px;
  letter-spacing: 1px;
  color: var(--app-text, #1f2f2b);
}

.pack-sub {
  margin: 5px 0 0;
  font-size: 11px;
  color: var(--app-text-sub, #7b8c87);
}

.qr-box {
  flex: none;
  text-align: center;
  font-size: 9.5px;
  color: var(--app-text-sub, #8a9a95);
}

.qr-box img {
  display: block;
  width: 104px;
  height: 104px;
  border: 1px solid var(--app-border, #e3ebe8);
  border-radius: 8px;
  padding: 4px;
  background: #fff;
}

.qr-fallback {
  width: 104px;
  height: 104px;
  display: flex;
  align-items: center;
  justify-content: center;
  border: 1px dashed var(--app-border, #dbe7e3);
  border-radius: 8px;
  font-size: 10px;
  color: var(--app-text-sub, #8a9a95);
}

.block {
  margin-top: 16px;
}

.block h3 {
  margin: 0 0 8px;
  font-size: 13px;
  color: var(--app-primary, #0f766e);
  letter-spacing: 0.5px;
}

.block h3 em {
  margin-left: 4px;
  font-style: normal;
  font-size: 11px;
  color: var(--app-text-sub, #7b8c87);
}

.info-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 4px 24px;
  font-size: 12.5px;
}

.info-grid .wide {
  grid-column: 1 / -1;
}

.info-grid span {
  color: var(--app-text-sub, #7b8c87);
  margin-right: 6px;
}

.info-grid b {
  font-weight: 600;
  color: var(--app-text, #1f2f2b);
}

.info-grid b.danger {
  color: #b91c1c;
}

.med-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
}

.med-table th,
.med-table td {
  padding: 7px 8px;
  text-align: left;
  border-bottom: 1px solid var(--app-border, #eef3f1);
}

.med-table th {
  background: rgba(15, 118, 110, 0.05);
  color: var(--app-text-sub, #5c6f6a);
  font-weight: 600;
}

.adherence {
  display: flex;
  flex-wrap: wrap;
  gap: 18px;
  font-size: 12.5px;
  color: var(--app-text-sub, #5c6f6a);
}

.adherence b {
  font-size: 17px;
  color: var(--app-text, #1f2f2b);
  margin-left: 3px;
}

.adherence .rate b {
  color: var(--app-primary, #0f766e);
}

.adherence .rate.good b { color: #0f766e; }
.adherence .rate.warn b { color: #b45309; }
.adherence .rate.bad b { color: #b91c1c; }
.adherence .rate.muted b { color: #7b8c87; }

.vital-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.vital-chip {
  display: flex;
  flex-direction: column;
  gap: 1px;
  padding: 6px 11px;
  border: 1px solid var(--app-border, #dbe7e3);
  border-radius: 9px;
  font-size: 12.5px;
  color: var(--app-text, #1f2f2b);
}

.vital-chip small {
  font-size: 9.5px;
  color: var(--app-text-sub, #8a9a95);
}

.vital-chip.high {
  border-color: rgba(194, 65, 12, 0.3);
  color: #b45309;
}

.vital-chip.low {
  border-color: rgba(29, 111, 184, 0.3);
  color: #1d6fb8;
}

.alert-list {
  margin: 0;
  padding-left: 18px;
  font-size: 12.5px;
  line-height: 1.8;
  color: var(--app-text-sub, #4d605b);
}

.alert-time {
  margin-right: 8px;
  color: var(--app-text-sub, #8a9a95);
  font-variant-numeric: tabular-nums;
}

.contact-row {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}

.contact-chip {
  display: flex;
  align-items: baseline;
  gap: 7px;
  padding: 6px 11px;
  border-radius: 9px;
  background: rgba(15, 118, 110, 0.05);
  font-size: 12px;
}

.contact-chip em {
  font-style: normal;
  color: var(--app-text-sub, #7b8c87);
  font-size: 11px;
}

.contact-chip i {
  font-style: normal;
  padding: 1px 6px;
  border-radius: 999px;
  background: rgba(15, 118, 110, 0.12);
  color: #0f766e;
  font-size: 10px;
}

.block-empty {
  margin: 0;
  font-size: 12px;
  color: var(--app-text-sub, #8a9a95);
}

.pack-foot {
  margin: 18px 0 0;
  padding-top: 10px;
  border-top: 1px solid var(--app-border, #eef3f1);
  font-size: 10.5px;
  line-height: 1.75;
  color: var(--app-text-sub, #8a9a95);
}

.empty-state {
  padding: 46px 10px;
  text-align: center;
  font-size: 12.5px;
  color: var(--app-text-sub, #7b8c87);
}

@media (max-width: 720px) {
  .pack {
    padding: 18px 16px;
  }

  .pack-top {
    flex-direction: column;
  }

  .info-grid {
    grid-template-columns: 1fr;
  }

  .med-table {
    font-size: 11.5px;
  }

  .med-table th:nth-child(4),
  .med-table td:nth-child(4) {
    display: none;
  }
}
</style>
