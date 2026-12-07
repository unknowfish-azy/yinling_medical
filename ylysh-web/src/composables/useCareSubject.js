import { useCareSubjectStore } from '../stores/careSubject'

/**
 * 页面统一从这里取「当前被守护者」，不要直接读 activeElderId。
 * 长者主体下取值与旧 activeElderId 完全一致，切换老人会自动跟随。
 */
export function useCareSubject() {
  const { subjectType, subjectId, subjectLabel } = useCareSubjectStore()
  return {
    subjectType,
    subjectId,
    subjectLabel
  }
}
