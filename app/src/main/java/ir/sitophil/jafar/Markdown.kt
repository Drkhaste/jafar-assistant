package ir.sitophil.jafar

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.*

/** رندر سبک Markdown: تیتر، فهرست، کد، پررنگ، کج و جدول ساده */
object Markdown {
    private val inline = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`|(?<![\\w*])\\*([^*\\s][^*]*?)\\*(?![\\w*])")

    fun render(md: String): CharSequence {
        val out = SpannableStringBuilder()
        var code = false
        for (raw in md.trim().lines()) {
            if (raw.trim().startsWith("```")) { code = !code; continue }
            if (code) { span(out, raw, TypefaceSpan("monospace")); out.append('\n'); continue }
            var line = raw
            if (line.trim().startsWith("|")) {
                if (line.all { it in "|-: " }) continue
                line = line.trim().trim('|').split('|').joinToString("  •  ") { it.trim() }
            }
            val head = Regex("^#{1,6}\\s+(.*)").find(line)
            val start = out.length
            if (head != null) addInline(out, head.groupValues[1])
            else addInline(out, line.replace(Regex("^(\\s*)[-*+]\\s+"), "$1• "))
            if (head != null) {
                out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(RelativeSizeSpan(1.2f), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            out.append('\n')
        }
        return out.trimEnd()
    }

    private fun span(out: SpannableStringBuilder, text: String, what: Any) {
        val s = out.length
        out.append(text)
        out.setSpan(what, s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun addInline(out: SpannableStringBuilder, line: String) {
        var last = 0
        for (m in inline.findAll(line)) {
            out.append(line.substring(last, m.range.first))
            val (bold, mono, italic) = m.destructured
            when {
                bold.isNotEmpty() -> span(out, bold, StyleSpan(Typeface.BOLD))
                mono.isNotEmpty() -> span(out, mono, TypefaceSpan("monospace"))
                else -> span(out, italic, StyleSpan(Typeface.ITALIC))
            }
            last = m.range.last + 1
        }
        out.append(line.substring(last))
    }
}
