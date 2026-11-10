// 老人ID → 姓名的前端映射。
// 后端目前没有老人表（medication_plan / voice_report 只存 elder_id），先用本地映射兜底；
// 后续后端提供 /api/elder/list 时，把这里换成接口数据即可。
const ELDER_NAMES = {
  1: '王秀兰',
  2: '李建国'
}

/**
 * 根据老人ID取姓名；未登记的ID回退为“老人#ID”，空值显示“未知老人”。
 */
export function getElderName(elderId) {
  if (elderId === null || elderId === undefined || elderId === '') return '未知老人'
  return ELDER_NAMES[String(elderId)] || `老人#${elderId}`
}
