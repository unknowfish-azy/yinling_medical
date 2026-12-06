// @vitest-environment happy-dom
/**
 * 隐私协议：正文完整可读，阻断弹窗必须同时提供"同意"和"不同意"。
 */
import { describe, expect, it } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import PrivacyConsentDialog from '../src/components/PrivacyConsentDialog.vue'
import PrivacyPolicyContent from '../src/components/PrivacyPolicyContent.vue'
import { PRIVACY_SECTIONS, PRIVACY_VERSION } from '../src/constants/privacyPolicy'

describe('隐私协议', () => {
  it('正文包含版本号与全部条款', () => {
    const wrapper = mount(PrivacyPolicyContent)
    const text = wrapper.text()
    expect(text).toContain(PRIVACY_VERSION)
    for (const section of PRIVACY_SECTIONS) {
      expect(text).toContain(section.title)
    }
    expect(PRIVACY_SECTIONS.length).toBeGreaterThanOrEqual(6)
  })

  it('阻断弹窗同时提供同意与不同意，并分别抛出事件', async () => {
    const wrapper = mount(PrivacyConsentDialog, {
      props: { modelValue: true },
      global: { plugins: [ElementPlus] },
      attachTo: document.body
    })
    await flushPromises()

    const buttons = Array.from(document.querySelectorAll('.el-dialog button'))
    const decline = buttons.find((button) => button.textContent.includes('不同意'))
    const agree = buttons.find((button) => button.textContent.includes('同意并继续'))
    expect(decline).toBeTruthy()
    expect(agree).toBeTruthy()

    decline.click()
    agree.click()
    await flushPromises()

    expect(wrapper.emitted('decline')).toHaveLength(1)
    expect(wrapper.emitted('agree')).toHaveLength(1)
    wrapper.unmount()
  })
})