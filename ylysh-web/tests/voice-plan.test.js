// @vitest-environment happy-dom
import { describe, expect, it } from 'vitest'
import { cnNumber, describeDraft, parseVoicePlan } from '../src/utils/voicePlan'

describe('中文数字转数值', () => {
  it('支持阿拉伯数字、中文整数与半', () => {
    expect(cnNumber('8')).toBe(8)
    expect(cnNumber('两')).toBe(2)
    expect(cnNumber('八')).toBe(8)
    expect(cnNumber('十')).toBe(10)
    expect(cnNumber('十一')).toBe(11)
    expect(cnNumber('二十三')).toBe(23)
    expect(cnNumber('半')).toBe(0.5)
  })

  it('无法识别时返回 null', () => {
    expect(cnNumber('')).toBeNull()
    expect(cnNumber('阿司匹林')).toBeNull()
  })
})

describe('语音添加用药解析', () => {
  it('完整一句话：药名、时间、每次用量、库存都能落位', () => {
    const draft = parseVoicePlan('小玲，帮我添加阿司匹林，早上八点，一次一片，库存30片')

    expect(draft.woke).toBe(true)
    expect(draft.medicineName).toBe('阿司匹林')
    expect(draft.remindTime).toBe('08:00:00')
    expect(draft.unitsPerDose).toBe(1)
    expect(draft.dosage).toBe('1片')
    expect(draft.stockQuantity).toBe(30)
    expect(draft.fields).toContain('药品名称')
    expect(draft.fields).toContain('提醒时间')
  })

  it('下午、晚上用 24 小时制换算，半小时也能识别', () => {
    expect(parseVoicePlan('硝苯地平下午三点半').remindTime).toBe('15:30:00')
    expect(parseVoicePlan('二甲双胍晚上八点半').remindTime).toBe('20:30:00')
    expect(parseVoicePlan('阿司匹林8:15').remindTime).toBe('08:15:00')
  })

  it('饭前饭后与睡前映射到固定提醒时间', () => {
    expect(parseVoicePlan('缬沙坦早饭后').remindTime).toBe('08:00:00')
    expect(parseVoicePlan('瑞舒伐他汀睡前').remindTime).toBe('21:00:00')
    expect(parseVoicePlan('二甲双胍晚饭后').remindTime).toBe('18:30:00')
  })

  it('带老人姓名时能对上老人列表', () => {
    const elders = [
      { id: 1, name: '王秀兰' },
      { id: 2, name: '李建国' }
    ]
    const draft = parseVoicePlan('给李建国新增氯吡格雷，早饭前，每天一次一片', { elders })

    expect(draft.elderName).toBe('李建国')
    expect(draft.medicineName).toBe('氯吡格雷')
    expect(draft.remindTime).toBe('07:30:00')
    expect(draft.unitsPerDose).toBe(1)
  })

  it('只改一个字段时不影响其他字段：说「时间改成」只返回时间', () => {
    const draft = parseVoicePlan('把提醒时间改到晚上七点')

    expect(draft.remindTime).toBe('19:00:00')
    expect(draft.medicineName).toBe('')
    expect(draft.fields).toEqual(['提醒时间'])
  })

  it('剂量带毫克时写成剂量文本，不当成每次片数', () => {
    const draft = parseVoicePlan('二甲双胍，一次100毫克，早上八点')

    expect(draft.dosage).toBe('100毫克')
    expect(draft.unitsPerDose).toBeNull()
    expect(draft.medicineName).toBe('二甲双胍')
  })

  it('只说药名时只回填药品名称，交给用户补时间', () => {
    const draft = parseVoicePlan('帮我添加银杏叶片')

    expect(draft.medicineName).toBe('银杏叶片')
    expect(draft.remindTime).toBe('')
    expect(draft.fields).toEqual(['药品名称'])
  })

  it('只喊唤醒词时只算唤醒，不会把名字当药名', () => {
    const draft = parseVoicePlan('小玲')

    expect(draft.woke).toBe(true)
    expect(draft.fields).toEqual([])
    expect(draft.medicineName).toBe('')
  })

  it('与用药无关的话不产生任何字段', () => {
    expect(parseVoicePlan('今天天气不错').fields).toEqual([])
    expect(parseVoicePlan('').fields).toEqual([])
  })
})

describe('语音回执文案', () => {
  it('按识别到的字段拼成一句可播报的话', () => {
    const draft = parseVoicePlan('帮我添加阿司匹林，早上八点，一次一片')

    expect(describeDraft(draft)).toBe('阿司匹林，1片，每天 08:00')
  })

  it('没有字段时不播报', () => {
    expect(describeDraft(parseVoicePlan(''))).toBe('')
  })
})

describe('频次、疗程与用法', () => {
  it('一天三次没给具体时间时按三餐规律排时间', () => {
    const draft = parseVoicePlan('小玲，帮我添加二甲双胍，一天三次')

    expect(draft.frequency).toBe(3)
    expect(draft.times).toEqual(['08:00:00', '12:30:00', '18:30:00'])
    expect(draft.remindTime).toBe('08:00:00')
    expect(draft.fields).toContain('每日频次')
  })

  it('显式时间排在第一位，其余按频次补齐', () => {
    const draft = parseVoicePlan('阿司匹林早上八点，每天两次')

    expect(draft.times).toEqual(['08:00:00', '18:30:00'])
    expect(draft.remindTime).toBe('08:00:00')
  })

  it('疗程按周换算成天数', () => {
    const draft = parseVoicePlan('阿莫西林，吃两周')

    expect(draft.courseDays).toBe(14)
    expect(draft.fields).toContain('疗程')
  })

  it('饭前饭后单独留字段，时间仍可落位', () => {
    const draft = parseVoicePlan('缬沙坦早饭后')

    expect(draft.mealRelation).toBe('饭后')
    expect(draft.remindTime).toBe('08:00:00')
    expect(draft.fields).toContain('饭前饭后')
  })

  it('多频次回执把每个时间点都念出来', () => {
    const draft = parseVoicePlan('阿司匹林，一天三次')

    expect(describeDraft(draft)).toBe('阿司匹林，每天 08:00、12:30、18:30 共3次')
  })
})

describe('称谓映射与剂量单位', () => {
  it('只有一位老人时，称谓能映射到老人档案', () => {
    const elders = [{ id: 1, name: '王秀兰' }]
    const draft = parseVoicePlan('给我妈添加阿司匹林', { elders })

    expect(draft.elderName).toBe('王秀兰')
    expect(draft.elderGuessed).toBe(true)
    expect(draft.medicineName).toBe('阿司匹林')
  })

  it('多位老人时不靠称谓硬猜', () => {
    const elders = [
      { id: 1, name: '王秀兰' },
      { id: 2, name: '李建国' }
    ]
    const draft = parseVoicePlan('给我妈添加阿司匹林', { elders })

    expect(draft.elderName).toBe('')
    expect(draft.elderGuessed).toBe(false)
  })

  it('半片保留小数剂量，不取整成一片', () => {
    const draft = parseVoicePlan('二甲双胍，一次半片')

    expect(draft.dosage).toBe('0.5片')
    expect(draft.unitsPerDose).toBeNull()
  })

  it('一片半换算成 1.5 片', () => {
    const draft = parseVoicePlan('二甲双胍，一次一片半')

    expect(draft.dosage).toBe('1.5片')
    expect(draft.unitsPerDose).toBeNull()
  })

  it('mg/ml 统一成中文单位', () => {
    expect(parseVoicePlan('二甲双胍，一次100mg').dosage).toBe('100毫克')
    expect(parseVoicePlan('布洛芬，一次10ml').dosage).toBe('10毫升')
  })

  it('听不清时只给近音候选，不替用户填药名', () => {
    const draft = parseVoicePlan('帮我添加阿斯匹')

    expect(draft.medicineName).toBe('')
    expect(draft.nameCandidates).toContain('阿司匹林')
  })
})
