import { describe, expect, it } from 'vitest'
import { escapeHtml, renderMarkdown } from '../src/utils/markdown'

describe('escapeHtml', () => {
  it('转义标签与引号', () => {
    expect(escapeHtml('<img src="x">')).toBe('&lt;img src=&quot;x&quot;&gt;')
  })

  it('空值安全', () => {
    expect(escapeHtml(null)).toBe('')
    expect(escapeHtml(undefined)).toBe('')
  })
})

describe('renderMarkdown', () => {
  it('渲染加粗、列表与换行', () => {
    const html = renderMarkdown('**重点**\n- 第一条\n- 第二条')
    expect(html).toContain('<strong>重点</strong>')
    expect(html).toContain('<span class="md-li">第一条</span>')
    expect(html).toContain('<br>')
  })

  it('先转义再渲染，阻断脚本注入', () => {
    const html = renderMarkdown('<script>alert(1)</script>')
    expect(html).not.toContain('<script>')
    expect(html).toContain('&lt;script&gt;')
  })

  it('手机号在输出前脱敏', () => {
    const html = renderMarkdown('联系电话 13812345678')
    expect(html).toContain('138****5678')
    expect(html).not.toContain('13812345678')
  })

  it('代码块与行内代码', () => {
    expect(renderMarkdown('```js\nconst a = 1\n```')).toContain('<pre class="md-code">')
    expect(renderMarkdown('执行 `npm test`')).toContain('<code>npm test</code>')
  })
})
