/** 轻量 markdown 渲染：先整体转义，再只插入自己的标签，模型输出无法注入 HTML。 */
export function renderMarkdown(source) {
  const esc = s => String(s || '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')

  const inline = text => {
    const codes = []
    let out = text.replace(/`([^`]+)`/g, (_, c) => {
      codes.push(c)
      return `\u0000${codes.length - 1}\u0000`
    })
    out = out.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
    out = out.replace(/\*([^*\n]+)\*/g, '<em>$1</em>')
    out = out.replace(/\u0000(\d+)\u0000/g, (_, i) => `<code>${codes[Number(i)]}</code>`)
    return out
  }

  const lines = esc(source).replace(/\r\n?/g, '\n').split('\n')
  const out = []
  let paragraph = []
  let inCode = false
  let codeLines = []

  const flushParagraph = () => {
    if (paragraph.length) {
      out.push(`<p>${paragraph.map(inline).join('<br>')}</p>`)
      paragraph = []
    }
  }

  for (const line of lines) {
    if (/^\s*```/.test(line)) {
      if (inCode) {
        out.push(`<pre><code>${codeLines.join('\n')}</code></pre>`)
        codeLines = []
        inCode = false
      } else {
        flushParagraph()
        inCode = true
      }
      continue
    }
    if (inCode) {
      codeLines.push(line)
      continue
    }
    const heading = line.match(/^\s*(#{1,4})\s+(.*)$/)
    if (heading) {
      flushParagraph()
      const level = Math.min(heading[1].length + 1, 4)
      out.push(`<h${level}>${inline(heading[2])}</h${level}>`)
      continue
    }
    if (/^\s*[-*+]\s+/.test(line)) {
      flushParagraph()
      out.push(`<div class="md-li">• ${inline(line.replace(/^\s*[-*+]\s+/, ''))}</div>`)
      continue
    }
    if (!line.trim()) {
      flushParagraph()
      continue
    }
    paragraph.push(line)
  }
  if (inCode) out.push(`<pre><code>${codeLines.join('\n')}</code></pre>`)
  flushParagraph()
  return out.join('')
}
