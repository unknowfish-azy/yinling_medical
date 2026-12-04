import { maskPhone } from './robotStorage'

/** HTML 转义：AI 回复中的用户输入先转义，避免 v-html 注入 */
export function escapeHtml(text) {
  return String(text ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

/** 轻量 Markdown：加粗、列表、代码与换行，先脱敏再转义 */
export function renderMarkdown(text) {
  let html = escapeHtml(maskPhone(text))
  html = html.replace(/```([\s\S]*?)```/g, (_, code) => `<pre class="md-code">${code.trim()}</pre>`)
  html = html.replace(/`([^`]+)`/g, '<code>$1</code>')
  html = html.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
  html = html.replace(/^### (.+)$/gm, '<span class="md-h">$1</span>')
  html = html.replace(/^## (.+)$/gm, '<span class="md-h">$1</span>')
  html = html.replace(/^[-*] (.+)$/gm, '<span class="md-li">$1</span>')
  html = html.replace(/\n/g, '<br>')
  return html
}
