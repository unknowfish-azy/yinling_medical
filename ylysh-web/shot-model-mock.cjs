/**
 * 模型中心首屏布局验收（mock 数据）。
 * 演示库当前未训练模型，真实数据只能看到空状态；这里拦截 /api/model/card
 * 返回一份结构完整的假数据，仅用于验证「判读 + 主次指标 + 主图 + 折叠」布局。
 * 不写数据库，截图里的数字不是项目真实结果。
 */
const { chromium } = require('playwright-core')
const BASE = 'http://localhost:8080'

const mockCard = {
  trained: true,
  summary: '基于真实用药记录的离线训练与可解释评测',
  lastGate: { passed: true, reason: 'AUC 0.78、召回 65%，达到上线门槛' },
  model: {
    version: 'lr-20261119',
    trainedAt: '2026-11-19 09:12',
    bestMetrics: { auc: 0.78, recall: 0.65, precision: 0.72, f1: 0.68, tp: 30, fn: 16, fp: 12, tn: 100 },
    dataset: { total: 158, trainSize: 100, calibrationSize: 20, testSize: 38 },
    crossValidation: { meanAuc: 0.76, stdAuc: 0.04, minAuc: 0.7, maxAuc: 0.82, meanRecall: 0.63 },
    calibration: { brierBefore: 0.2, brierAfter: 0.18, eceBefore: 0.1, eceAfter: 0.06, calibrationSize: 20, curve: [] },
    benchmark: { available: true, meanAuc: 0.72, stdAuc: 0.05, meanRecallCalibrated: 0.5, meanPrecisionAtK: 0.4, note: '同一口径对比完成' },
    groupEvaluation: { note: '按老人分组评估', groups: [{ name: '70 岁以下', auc: 0.8, samples: 20, recall: 0.7, reliable: true }] },
    dataQuality: {
      positives: 46, negatives: 112, start: '2026-08-20', end: '2026-11-18',
      duplicateCount: 0, elderCount: 1, labelDefinition: '已标记漏服为阳性',
      leakageGuard: '特征只取预警前 7 天', warnings: []
    },
    validation: {
      stratified: { label: '分层切分', auc: 0.78, testSize: 38, recall: 0.65 },
      group: { label: '按老人分组', auc: 0.75, testSize: 38, recall: 0.62, testGroups: 1 },
      temporal: { label: '时间外验证', auc: 0.73, testSize: 30, recall: 0.6 }
    },
    algorithm: '逻辑回归 + Platt 校准',
    bestThreshold: 0.42,
    positiveRate: 0.29,
    aucCiLower: 0.7,
    aucCiUpper: 0.85,
    warnings: [],
    roc: [],
    importance: [],
    lossCurve: []
  },
  versions: [{
    version: 'lr-20261119', status: 'active', statusLabel: '当前线上', auc: 0.78,
    sampleTotal: 158, gateResult: '通过', createdAt: '2026-11-19 09:12'
  }],
  drift: {
    available: true, overall: '分布稳定', maxSmd: 0.12, maxFeature: '服药确认率',
    features: [], advice: '暂无异常', psiAvailable: false, note: '', retrainRecommended: false
  },
  notes: [],
  config: {}
}

async function login(page, path, user) {
  const res = await page.request.post(BASE + path, { data: user })
  const body = await res.json()
  if (body.code !== 0) throw new Error(`登录失败 ${path}: ${body.message}`)
  return body.data
}

;(async () => {
  const browser = await chromium.launch({ channel: 'msedge', headless: true })
  const page = await browser.newPage({ viewport: { width: 1440, height: 1100 }, deviceScaleFactor: 2 })
  const errors = []
  page.on('pageerror', (e) => errors.push(String(e)))
  page.on('console', (m) => m.type() === 'error' && errors.push('CONSOLE: ' + m.text()))

  await page.route('**/api/model/card', (route) =>
    route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: 0, data: mockCard }) })
  )
  await page.route('**/api/model/drift/history*', (route) =>
    route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: 0, data: { points: [] } }) })
  )

  const family = await login(page, '/api/auth/login', { username: 'wang', password: '123456' })
  const admin = await login(page, '/api/admin/auth/login', { username: 'admin', password: '123456' })
  await page.goto(BASE + '/login')
  await page.evaluate(({ f, a }) => {
    localStorage.setItem('ylysh_token', f.token)
    localStorage.setItem('ylysh_user', JSON.stringify(f.user))
    localStorage.setItem('ylysh_elders', JSON.stringify(f.elders || []))
    localStorage.setItem('ylysh_admin_token', a.token)
    localStorage.setItem('ylysh_admin_user', JSON.stringify(a.user))
  }, { f: family, a: admin })

  await page.goto(BASE + '/model', { waitUntil: 'networkidle' })
  await page.waitForTimeout(2200)
  await page.screenshot({ path: 'D:/Medical/.shots/model-mock-first.png', fullPage: true })

  const verdictText = await page.locator('.verdict h3').textContent().catch(() => '(无)')
  console.log('判读:', verdictText)
  console.log('首屏板块数:', await page.locator('.verdict, .kpi-grid, .hero-chart, .more-bar').count())

  await page.locator('.more-bar').first().click()
  await page.waitForTimeout(1100)
  await page.screenshot({ path: 'D:/Medical/.shots/model-mock-expanded.png', fullPage: true })
  console.log('展开后 detail 可见:', await page.locator('.detail-stack').isVisible())
  console.log(errors.length ? 'ERRORS: ' + errors.join(' | ') : 'ok')
  await browser.close()
})()
