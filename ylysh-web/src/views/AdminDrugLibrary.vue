<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { deleteAdminDrug, getAdminDrugs, saveAdminDrug } from '../api/admin'

const props = defineProps({
  /** 管理端窄屏：表格改为卡片流，避免横向滚动 */
  narrow: { type: Boolean, default: false }
})

const CRITICALITY = [
  { value: 'L1', label: 'L1 关键（漏服后果重）' },
  { value: 'L2', label: 'L2 常规' },
  { value: 'L3', label: 'L3 低风险' }
]
const MEAL_ADVICE = ['餐前', '餐后', '空腹', '随餐', '不限']

const rows = ref([])
const total = ref(0)
const categories = ref([])
const loading = ref(false)
const saving = ref(false)
const keyword = ref('')
const category = ref('')
const page = ref(1)
const size = ref(20)

const dialogVisible = ref(false)
const editingId = ref(null)

// 只读详情抽屉：列表字段不全，肾肝功能与老年提示需要单独查看
const detailVisible = ref(false)
const detailDrug = ref(null)
const detailCriticality = computed(() => {
  const hit = CRITICALITY.find((item) => item.value === detailDrug.value?.criticality)
  return hit ? hit.label : detailDrug.value?.criticality || '—'
})

function openDetail(row) {
  detailDrug.value = row
  detailVisible.value = true
}

function editFromDetail() {
  const row = detailDrug.value
  detailVisible.value = false
  if (row) openEdit(row)
}
const formRef = ref(null)
const form = reactive(emptyForm())

function emptyForm() {
  return {
    genericName: '',
    ingredient: '',
    aliases: '',
    atcCode: '',
    category: '',
    criticality: 'L2',
    dosageForm: '',
    standardDose: '',
    maxDailyDose: null,
    doseUnit: '',
    mealAdvice: '',
    renalNote: '',
    hepaticNote: '',
    elderlyNote: '',
    source: ''
  }
}

const rules = {
  genericName: [{ required: true, message: '请填写通用名', trigger: 'blur' }],
  criticality: [{ required: true, message: '请选择关键性', trigger: 'change' }]
}

const dialogTitle = computed(() => (editingId.value ? '编辑药品主数据' : '新增药品主数据'))

async function load() {
  loading.value = true
  try {
    const data = await getAdminDrugs({
      keyword: keyword.value.trim(),
      category: category.value,
      page: page.value,
      size: size.value
    })
    rows.value = data.items || []
    total.value = data.total || 0
    categories.value = data.categories || []
  } catch (error) {
    ElMessage.error(error.message || '药品列表加载失败')
  } finally {
    loading.value = false
  }
}

function search() {
  page.value = 1
  load()
}

function resetFilter() {
  keyword.value = ''
  category.value = ''
  page.value = 1
  load()
}

function openCreate() {
  editingId.value = null
  Object.assign(form, emptyForm())
  dialogVisible.value = true
}

function openEdit(row) {
  editingId.value = row.id
  Object.assign(form, emptyForm(), {
    genericName: row.genericName ?? '',
    ingredient: row.ingredient ?? '',
    aliases: row.aliases ?? '',
    atcCode: row.atcCode ?? '',
    category: row.category ?? '',
    criticality: row.criticality || 'L2',
    dosageForm: row.dosageForm ?? '',
    standardDose: row.standardDose ?? '',
    maxDailyDose: row.maxDailyDose ?? null,
    doseUnit: row.doseUnit ?? '',
    mealAdvice: row.mealAdvice ?? '',
    renalNote: row.renalNote ?? '',
    hepaticNote: row.hepaticNote ?? '',
    elderlyNote: row.elderlyNote ?? '',
    source: row.source ?? ''
  })
  dialogVisible.value = true
}

async function submit() {
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return
  saving.value = true
  try {
    await saveAdminDrug({ ...form }, editingId.value)
    ElMessage.success(editingId.value ? '已保存，剂量校验与图谱立即生效' : '已新增，剂量校验与图谱立即生效')
    dialogVisible.value = false
    await load()
  } catch (error) {
    ElMessage.error(error.message || '保存失败')
  } finally {
    saving.value = false
  }
}

async function remove(row) {
  if (row.planUsage > 0) {
    ElMessage.warning(`该药仍被 ${row.planUsage} 条启用中的用药计划使用，请先调整计划`)
    return
  }
  try {
    await ElMessageBox.confirm(
      `删除「${row.genericName}」后，剂量校验会退回内置词典的结论。确认删除？`,
      '删除药品主数据',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await deleteAdminDrug(row.id)
    ElMessage.success('已删除')
    if (rows.value.length === 1 && page.value > 1) page.value -= 1
    await load()
  } catch (error) {
    ElMessage.error(error.message || '删除失败')
  }
}

onMounted(load)
</script>

<template>
  <div class="drug-admin">
    <div class="panel-head">
      <div>
        <h3 class="section-title">药品主数据</h3>
        <p class="section-sub">
          这里维护的是「可运营覆盖层」：同名条目覆盖内置词典的结论，没填的字段继续用词典；
          保存后剂量校验、用药安全与知识图谱立即生效，无需重启。
        </p>
      </div>
      <div class="head-actions">
        <el-input
          v-model="keyword"
          placeholder="通用名 / 成分 / 别名 / 类别"
          clearable
          style="width: 220px"
          @keyup.enter="search"
          @clear="search"
        />
        <el-select v-model="category" placeholder="全部类别" clearable style="width: 140px" @change="search">
          <el-option v-for="item in categories" :key="item" :label="item" :value="item" />
        </el-select>
        <el-button :loading="loading" @click="search">查询</el-button>
        <el-button text @click="resetFilter">重置</el-button>
        <el-button type="primary" @click="openCreate">新增药品</el-button>
      </div>
    </div>

    <el-table
      v-if="!props.narrow"
      v-loading="loading"
      :data="rows"
      style="width: 100%"
      row-key="id"
      class="drug-table"
      @row-click="openDetail"
    >
      <el-table-column label="通用名" min-width="170">
        <template #default="{ row }">
          <div class="name-cell">
            <span class="name">{{ row.genericName }}</span>
            <el-tag v-if="row.overridesCatalog" size="small" type="warning" effect="plain">覆盖内置词典</el-tag>
          </div>
          <div v-if="row.aliases" class="alias">{{ row.aliases }}</div>
        </template>
      </el-table-column>
      <el-table-column prop="category" label="类别" width="100">
        <template #default="{ row }">{{ row.category || '—' }}</template>
      </el-table-column>
      <el-table-column label="关键性" width="96">
        <template #default="{ row }">
          <el-tag size="small" :type="row.criticality === 'L1' ? 'danger' : row.criticality === 'L3' ? 'info' : 'success'" effect="plain">
            {{ row.criticality }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="剂量" min-width="170">
        <template #default="{ row }">
          <span>{{ row.standardDose || '—' }}</span>
          <span v-if="row.maxDailyDose" class="dose-limit">
            上限 {{ row.maxDailyDose }}{{ row.doseUnit || '' }}
          </span>
        </template>
      </el-table-column>
      <el-table-column label="餐前后" width="90">
        <template #default="{ row }">{{ row.mealAdvice || '—' }}</template>
      </el-table-column>
      <el-table-column label="在服计划" width="92">
        <template #default="{ row }">
          <span :class="{ used: row.planUsage > 0 }">{{ row.planUsage }}</span>
        </template>
      </el-table-column>
      <el-table-column label="来源" min-width="130">
        <template #default="{ row }">
          <span class="source">{{ row.source || '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="130" fixed="right">
        <template #default="{ row }">
          <el-button size="small" text type="primary" @click.stop="openEdit(row)">编辑</el-button>
          <el-button size="small" text type="danger" @click.stop="remove(row)">删除</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <div class="empty">
          还没有维护过药品主数据。新增后会覆盖内置词典的同名结论；不新增也能正常用药，只是没有剂量区间与肾肝功能提示。
        </div>
      </template>
    </el-table>

    <div v-else class="admin-mobile-cards" v-loading="loading">
      <article
        v-for="row in rows"
        :key="row.id"
        class="admin-mobile-card is-clickable"
        @click="openDetail(row)"
      >
        <div class="mc-head">
          <div class="mc-title">
            <b>{{ row.genericName }}</b>
            <em>{{ row.aliases || '无别名' }} · {{ row.category || '未分类' }}</em>
          </div>
          <el-tag
            size="small"
            :type="row.criticality === 'L1' ? 'danger' : row.criticality === 'L3' ? 'info' : 'success'"
            effect="plain"
          >
            {{ row.criticality }}
          </el-tag>
        </div>
        <div class="mc-meta">
          <span>
            <em>剂量</em>{{ row.standardDose || '—' }}
            <template v-if="row.maxDailyDose">· 上限 {{ row.maxDailyDose }}{{ row.doseUnit || '' }}</template>
          </span>
          <span><em>餐前后</em>{{ row.mealAdvice || '—' }}</span>
          <span><em>在服计划</em>{{ row.planUsage ?? 0 }}</span>
          <span>
            <em>来源</em>{{ row.source || '—' }}
            <template v-if="row.overridesCatalog">· 覆盖内置词典</template>
          </span>
        </div>
        <div class="mc-actions">
          <el-button size="small" @click.stop="openEdit(row)">编辑</el-button>
          <el-button size="small" type="danger" plain @click.stop="remove(row)">删除</el-button>
        </div>
      </article>
      <div v-if="!rows.length && !loading" class="admin-mobile-empty">还没有维护过药品主数据</div>
    </div>

    <div class="pager">
      <el-pagination
        v-model:current-page="page"
        v-model:page-size="size"
        :total="total"
        :page-sizes="[10, 20, 50]"
        layout="total, sizes, prev, pager, next"
        background
        @current-change="load"
        @size-change="search"
      />
    </div>

    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="720px" top="6vh">
      <el-form ref="formRef" :model="form" :rules="rules" label-width="96px">
        <div class="form-grid">
          <el-form-item label="通用名" prop="genericName">
            <el-input v-model="form.genericName" placeholder="如 二甲双胍" />
          </el-form-item>
          <el-form-item label="成分">
            <el-input v-model="form.ingredient" placeholder="留空则与通用名相同" />
          </el-form-item>
          <el-form-item label="别名" class="span-2">
            <el-input v-model="form.aliases" placeholder="商品名与常见写法，逗号分隔：格华止,盐酸二甲双胍" />
          </el-form-item>
          <el-form-item label="类别">
            <el-input v-model="form.category" placeholder="如 降糖" />
          </el-form-item>
          <el-form-item label="关键性" prop="criticality">
            <el-select v-model="form.criticality" style="width: 100%">
              <el-option v-for="item in CRITICALITY" :key="item.value" :label="item.label" :value="item.value" />
            </el-select>
          </el-form-item>
          <el-form-item label="剂型">
            <el-input v-model="form.dosageForm" placeholder="片剂 / 胶囊 / 注射液" />
          </el-form-item>
          <el-form-item label="餐前后">
            <el-select v-model="form.mealAdvice" clearable style="width: 100%">
              <el-option v-for="item in MEAL_ADVICE" :key="item" :label="item" :value="item" />
            </el-select>
          </el-form-item>
          <el-form-item label="常用剂量">
            <el-input v-model="form.standardDose" placeholder="如 0.5g bid" />
          </el-form-item>
          <el-form-item label="日剂量上限">
            <div class="dose-input">
              <el-input-number v-model="form.maxDailyDose" :min="0" :precision="2" :controls="false" placeholder="如 2000" style="width: 100%" />
              <el-input v-model="form.doseUnit" placeholder="单位" style="width: 88px" />
            </div>
          </el-form-item>
          <el-form-item label="肾功能提示" class="span-2">
            <el-input v-model="form.renalNote" type="textarea" :rows="2" placeholder="如 eGFR<45 减量，<30 禁用" />
          </el-form-item>
          <el-form-item label="肝功能提示" class="span-2">
            <el-input v-model="form.hepaticNote" type="textarea" :rows="2" placeholder="如 严重肝功能不全禁用" />
          </el-form-item>
          <el-form-item label="老年提示" class="span-2">
            <el-input v-model="form.elderlyNote" type="textarea" :rows="2" placeholder="如 Beers 标准：老年人慎用，易致低血糖" />
          </el-form-item>
          <el-form-item label="来源" class="span-2">
            <el-input v-model="form.source" placeholder="留空记为「管理端维护」，可填药师审核批次" />
          </el-form-item>
        </div>
        <p class="form-tip">
          这几项会进入剂量校验的提示话术。信息不足时系统返回「信息不足」，不会判为「正常」。
        </p>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
      </template>
    </el-dialog>

    <el-drawer
      v-model="detailVisible"
      class="admin-dialog"
      size="min(480px, 92vw)"
      append-to-body
    >
      <template #header>
        <div class="drug-drawer-head">
          <span class="drug-drawer-title">{{ detailDrug?.genericName || '药品详情' }}</span>
          <el-tag
            v-if="detailDrug"
            size="small"
            :type="detailDrug.criticality === 'L1' ? 'danger' : detailDrug.criticality === 'L3' ? 'info' : 'success'"
            effect="plain"
          >
            {{ detailCriticality }}
          </el-tag>
        </div>
      </template>

      <div v-if="detailDrug" class="drug-detail">
        <div class="drug-detail-grid">
          <div class="drug-detail-row"><span>成分</span><b>{{ detailDrug.ingredient || '—' }}</b></div>
          <div class="drug-detail-row"><span>别名</span><b>{{ detailDrug.aliases || '—' }}</b></div>
          <div class="drug-detail-row"><span>类别</span><b>{{ detailDrug.category || '—' }}</b></div>
          <div class="drug-detail-row"><span>剂型</span><b>{{ detailDrug.dosageForm || '—' }}</b></div>
          <div class="drug-detail-row"><span>常用剂量</span><b>{{ detailDrug.standardDose || '—' }}</b></div>
          <div class="drug-detail-row">
            <span>日剂量上限</span>
            <b>{{ detailDrug.maxDailyDose ? detailDrug.maxDailyDose + (detailDrug.doseUnit || '') : '—' }}</b>
          </div>
          <div class="drug-detail-row"><span>餐前后</span><b>{{ detailDrug.mealAdvice || '—' }}</b></div>
          <div class="drug-detail-row"><span>在服计划</span><b>{{ detailDrug.planUsage ?? 0 }} 条</b></div>
          <div class="drug-detail-row"><span>来源</span><b>{{ detailDrug.source || '管理端维护' }}</b></div>
          <div class="drug-detail-row">
            <span>词典关系</span>
            <b>{{ detailDrug.overridesCatalog ? '覆盖内置词典' : '未覆盖，沿用词典' }}</b>
          </div>
        </div>

        <div class="drug-detail-block">
          <h4>特殊人群提示</h4>
          <p><em>肾功能</em>{{ detailDrug.renalNote || '未维护，剂量校验会提示信息不足' }}</p>
          <p><em>肝功能</em>{{ detailDrug.hepaticNote || '未维护' }}</p>
          <p><em>老年人</em>{{ detailDrug.elderlyNote || '未维护' }}</p>
        </div>

        <div class="drug-detail-actions">
          <el-button @click="detailVisible = false">关闭</el-button>
          <el-button type="primary" @click="editFromDetail">编辑此药</el-button>
        </div>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.drug-admin {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.panel-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  flex-wrap: wrap;
}
.section-sub {
  margin: 6px 0 0;
  font-size: 12.5px;
  line-height: 1.7;
  color: var(--app-text-muted);
  max-width: 660px;
}
.head-actions {
  display: flex;
  gap: 8px;
  align-items: center;
  flex-wrap: wrap;
}
.name-cell {
  display: flex;
  align-items: center;
  gap: 6px;
}
.name {
  font-weight: 600;
  color: var(--app-text);
}
.alias {
  margin-top: 2px;
  font-size: 12px;
  color: var(--app-text-muted);
}
.dose-limit {
  margin-left: 8px;
  font-size: 12px;
  color: var(--app-text-muted);
}
.used {
  color: var(--app-primary-dark);
  font-weight: 600;
}
.source {
  font-size: 12px;
  color: var(--app-text-muted);
}
.empty {
  padding: 20px 12px;
  font-size: 13px;
  line-height: 1.8;
  color: var(--app-text-muted);
}
.pager {
  display: flex;
  justify-content: flex-end;
}
.form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  column-gap: 16px;
}
.span-2 {
  grid-column: span 2;
}
.dose-input {
  display: flex;
  gap: 8px;
  width: 100%;
}
.form-tip {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--app-text-muted);
}
.drug-table :deep(.el-table__row) {
  cursor: pointer;
}
.drug-drawer-head {
  display: flex;
  align-items: center;
  gap: 10px;
}
.drug-drawer-title {
  font-size: 16px;
  font-weight: 700;
  color: #10293c;
}
.drug-detail {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.drug-detail-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 12px;
}
.drug-detail-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 12px;
  background: rgba(219, 234, 254, 0.32);
  border: 1px solid rgba(148, 183, 209, 0.22);
  border-radius: 10px;
}
.drug-detail-row span {
  font-size: 11.5px;
  color: #7c98ab;
}
.drug-detail-row b {
  font-size: 13px;
  font-weight: 600;
  color: #163243;
  word-break: break-all;
}
.drug-detail-block {
  padding: 12px 14px;
  background: rgba(239, 246, 255, 0.6);
  border: 1px solid rgba(148, 183, 209, 0.24);
  border-radius: 12px;
}
.drug-detail-block h4 {
  margin: 0 0 8px;
  font-size: 13px;
  color: #10293c;
}
.drug-detail-block p {
  display: flex;
  gap: 10px;
  margin: 6px 0 0;
  font-size: 12.5px;
  line-height: 1.6;
  color: #3f5b6c;
}
.drug-detail-block em {
  flex: none;
  width: 52px;
  font-style: normal;
  color: #7c98ab;
}
.drug-detail-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding-top: 4px;
}
@media (max-width: 760px) {
  .form-grid {
    grid-template-columns: minmax(0, 1fr);
  }
  .span-2 {
    grid-column: span 1;
  }
  .drug-detail-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
