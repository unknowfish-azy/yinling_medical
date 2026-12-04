// 本地模拟数据，联调后端时把 src/config.js 中的 USE_MOCK 改为 false。
// 字段与后端实体保持一致：medication_plan / voice_report。
let planId = 3

let plans = [
  {
    id: 1,
    elderId: 1,
    medicineName: '苯磺酸氨氯地平片',
    dosage: '1片',
    remindTime: '08:00:00',
    status: 1
  },
  {
    id: 2,
    elderId: 1,
    medicineName: '二甲双胍缓释片',
    dosage: '1片',
    remindTime: '12:30:00',
    status: 1
  },
  {
    id: 3,
    elderId: 2,
    medicineName: '阿托伐他汀钙片',
    dosage: '1片',
    remindTime: '20:00:00',
    status: 0
  }
]

const alerts = [
  {
    id: 101,
    elderId: 1,
    time: '2026-10-23 08:35:00',
    asrText: '我今天早上忘记吃药了',
    status: 5,
    statusDesc: '需关注'
  },
  {
    id: 102,
    elderId: 2,
    time: '2026-10-23 09:12:00',
    asrText: '这个药怎么吃啊，是不是吃两片',
    status: 5,
    statusDesc: '需关注'
  },
  {
    id: 103,
    elderId: 1,
    time: '2026-10-22 21:05:00',
    asrText: '我头有点晕，不太舒服',
    status: 5,
    statusDesc: '需关注'
  }
]

const delay = (data, ms = 300) =>
  new Promise((resolve) => setTimeout(() => resolve({ data }), ms))

export const mockApi = {
  listPlans() {
    return delay({ code: 0, message: 'ok', data: plans.map((item) => ({ ...item })) })
  },

  savePlan(payload) {
    const duplicated = plans.find(
      (item) =>
        item.status === 1 &&
        String(item.elderId) === String(payload.elderId) &&
        item.medicineName === payload.medicineName &&
        item.remindTime === payload.remindTime
    )
    if (duplicated) {
      return delay({
        code: 0,
        message: 'ok',
        data: { id: duplicated.id, created: false, duplicate: true, medicineName: duplicated.medicineName }
      })
    }
    const plan = {
      id: ++planId,
      status: 1,
      ...payload
    }
    plans = [plan, ...plans]
    return delay({
      code: 0,
      message: 'ok',
      data: { id: plan.id, created: true, duplicate: false, medicineName: plan.medicineName }
    })
  },

  listAlerts() {
    return delay({ code: 0, message: 'ok', data: alerts.map((item) => ({ ...item })) })
  },

  statisticsDashboard() {
    const label = (offset) => {
      const date = new Date()
      date.setDate(date.getDate() - offset)
      const pad = (n) => String(n).padStart(2, '0')
      return `${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
    }
    const days = [6, 5, 4, 3, 2, 1, 0].map(label)
    const rates = [80, 100, 75, 100, 50, 75, 75]
    const counts = [0, 1, 0, 2, 0, 0, 0]
    return delay({
      code: 0,
      message: 'ok',
      data: {
        today: { total: 4, taken: 3, missed: 1 },
        trend: days.map((date, index) => ({ date, rate: rates[index] })),
        alert: {
          total: 3,
          trend: days.map((date, index) => ({ date, count: counts[index] }))
        }
      }
    })
  }
}
