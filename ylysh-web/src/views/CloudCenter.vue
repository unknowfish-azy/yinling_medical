<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { getCloudStatus, probeCloudCapabilities } from '../api/cloud'

const status = ref({})
const loading = ref(false)
const probing = ref(false)

const capabilities = computed(() => status.value.capabilities || [])
const configured = computed(() => Boolean(status.value.configured))
const readyCount = computed(
  () => capabilities.value.filter((item) => item.status === 'ready').length
)

async function load() {
  loading.value = true
  try {
    status.value = await getCloudStatus()
  } catch {
    // 拦截器已提示
  } finally {
    loading.value = false
  }
}

async function runProbe() {
  probing.value = true
  try {
    status.value = await probeCloudCapabilities()
    if (readyCount.value === capabilities.value.length) {
      ElMessage.success('自检完成，四项华为云能力均调用正常')
    } else {
      ElMessage.warning(`自检完成，${readyCount.value}/${capabilities.value.length} 项调用正常，其余已自动降级`)
    }
  } catch {
    // 拦截器已提示
  } finally {
    probing.value = false
  }
}

function tagType(status) {
  if (status === 'ready') return 'success'
  if (status === 'failed') return 'danger'
  if (status === 'untested') return 'info'
  return 'warning'
}

onMounted(load)
</script>

<template>
  <div v-loading="loading" class="cloud page">
    <div class="page-header">
      <div>
        <h2>华为云能力中心</h2>
        <p class="sub">
          SIS 语音合成/识别、OCR 药盒识别、内容审核均已接入真实华为云服务；
          点击「真实调用测试」会发起一次最小成本请求，展示实际时延与返回结果。
        </p>
      </div>
      <div class="head-actions">
        <el-tag :type="configured ? 'success' : 'info'" effect="plain" size="small">
          {{ configured ? '凭据已配置' : '凭据未配置' }}
        </el-tag>
        <el-button size="small" plain @click="load">刷新状态</el-button>
        <el-button
          size="small"
          type="primary"
          :loading="probing"
          :disabled="!configured"
          @click="runProbe"
        >
          真实调用测试
        </el-button>
      </div>
    </div>

    <div class="panel meta-bar">
      <div class="meta-item">
        <span>服务商</span>
        <b>{{ status.provider || '华为云' }}</b>
      </div>
      <div class="meta-item">
        <span>区域</span>
        <b>{{ status.region || '—' }}</b>
      </div>
      <div class="meta-item">
        <span>AK</span>
        <b>{{ status.akMasked || '未配置' }}</b>
      </div>
      <div class="meta-item">
        <span>项目 ID</span>
        <b>{{ status.projectIdMasked || '未配置' }}</b>
      </div>
      <div class="meta-item">
        <span>最近自检</span>
        <b>{{ status.lastProbeAt || '尚未测试' }}</b>
      </div>
      <div class="meta-item">
        <span>可用能力</span>
        <b>{{ readyCount }} / {{ capabilities.length }}</b>
      </div>
    </div>

    <section class="cap-grid">
      <div v-for="cap in capabilities" :key="cap.key" class="panel cap-card">
        <div class="cap-head">
          <div>
            <div class="cap-name">{{ cap.name }}</div>
            <div class="cap-provider">{{ cap.provider }}</div>
          </div>
          <el-tag :type="tagType(cap.status)" effect="light" size="small">
            {{ cap.statusText }}
          </el-tag>
        </div>

        <p class="cap-purpose">{{ cap.purpose }}</p>

        <div class="cap-result">
          <div v-if="cap.checkedAt" class="result-line">
            <span class="latency">耗时 {{ cap.latencyMs }} ms</span>
            <span class="checked">{{ cap.checkedAt }}</span>
          </div>
          <div v-if="cap.output" class="output">{{ cap.output }}</div>
          <div v-if="cap.error" :class="cap.status === 'unavailable' ? 'warn' : 'error'">
            {{ cap.error }}
          </div>
          <div v-if="!cap.output && !cap.error" class="idle">
            {{ cap.detail || '尚未调用，点击右上角「真实调用测试」发起一次最小成本请求' }}
          </div>
        </div>

        <div class="cap-foot">
          <span class="foot-label">降级方案</span>
          <span>{{ cap.fallback }}</span>
        </div>
      </div>
    </section>

    <div class="panel flow-panel">
      <div class="panel-title">云能力在业务中的位置</div>
      <div class="flow">
        <div class="flow-item"><b>用药提醒</b><span>家属设置计划</span></div>
        <div class="arrow">→</div>
        <div class="flow-item"><b>TTS</b><span>合成语音播报</span></div>
        <div class="arrow">→</div>
        <div class="flow-item"><b>老人确认</b><span>说“我吃药了”</span></div>
        <div class="arrow">→</div>
        <div class="flow-item"><b>ASR</b><span>语音转文字</span></div>
        <div class="arrow">→</div>
        <div class="flow-item"><b>内容审核</b><span>识别不适表达</span></div>
        <div class="arrow">→</div>
        <div class="flow-item"><b>自动核销</b><span>异常转社区工单</span></div>
      </div>
      <p class="flow-note">
        OCR 独立用于「药盒拍照识别药名 → 自动生成用药计划」，识别失败时家属可手动录入，不阻断流程。
      </p>
    </div>
  </div>
</template>

<style scoped>
.cloud {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.head-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.panel {
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);
  padding: 16px 18px;
  transition: box-shadow var(--app-transition), transform var(--app-transition),
    border-color var(--app-transition);
}

.panel:hover {
  border-color: var(--app-border-strong);
  box-shadow: var(--app-shadow-md);
}

.meta-bar {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 12px;
}

.meta-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12px;
  color: #8a9199;
}

.meta-item b {
  font-size: 14px;
  font-weight: 600;
  color: #10302c;
  word-break: break-all;
}

.cap-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}

.cap-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.cap-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.cap-name {
  font-size: 15px;
  font-weight: 600;
  color: #0f172a;
}

.cap-provider {
  margin-top: 2px;
  font-size: 12px;
  color: #8a9199;
}

.cap-purpose {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
  color: #4b5563;
}

.cap-result {
  min-height: 84px;
  padding: 10px 12px;
  border-radius: 10px;
  background: #f8fafc;
  border: 1px solid #eef2f6;
  font-size: 12px;
}

.result-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 6px;
  color: #8a9199;
}

.latency {
  color: #0d9488;
  font-weight: 600;
}

.output {
  color: #166534;
  line-height: 1.6;
  word-break: break-all;
}

.error {
  color: #b91c1c;
  line-height: 1.6;
  word-break: break-all;
}

.warn {
  color: #b45309;
  line-height: 1.6;
  word-break: break-all;
}

.idle {
  color: #9aa3ab;
  line-height: 1.6;
}

.cap-foot {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding-top: 10px;
  border-top: 1px dashed #e8edf2;
  font-size: 12px;
  color: #6b7280;
  line-height: 1.6;
}

.foot-label {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: 4px;
  background: #fef3c7;
  color: #92400e;
}

.flow-panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.panel-title {
  font-size: 14px;
  font-weight: 600;
  color: #10302c;
}

.flow {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.flow-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 104px;
  padding: 10px 12px;
  border-radius: 10px;
  background: #f0fdfa;
  border: 1px solid #ccfbf1;
}

.flow-item b {
  font-size: 13px;
  color: #0f766e;
}

.flow-item span {
  font-size: 12px;
  color: #5f6b72;
}

.arrow {
  color: #94a3b8;
  font-size: 14px;
}

.flow-note {
  margin: 0;
  font-size: 12px;
  color: #8a9199;
}

@media (max-width: 1100px) {
  .meta-bar {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }

  .cap-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
