import { computed, ref } from 'vue'
import { useElderStore } from './elder'

/**
 * 当前照护主体（模块级单例）
 *
 * 一期只有长者主体，但把「当前被守护者」从 elderId 解耦：
 * 后续接入儿童 / 青少年 / 特殊支持时，只扩展 subjectType 与取值来源，
 * 页面不再直接假设当前对象一定是老人。
 */
export const DEFAULT_SUBJECT_TYPE = 'elder'
export const SUBJECT_TYPES = [DEFAULT_SUBJECT_TYPE]

const subjectType = ref(DEFAULT_SUBJECT_TYPE)

const subjectId = computed(() => {
  if (subjectType.value !== DEFAULT_SUBJECT_TYPE) return null
  return useElderStore().activeElderId.value
})

const subjectLabel = computed(() => {
  if (subjectType.value !== DEFAULT_SUBJECT_TYPE) return ''
  return useElderStore().activeElder.value?.name || ''
})

function resetCareSubject() {
  subjectType.value = DEFAULT_SUBJECT_TYPE
}

export function useCareSubjectStore() {
  return {
    subjectType,
    subjectId,
    subjectLabel,
    resetCareSubject
  }
}
