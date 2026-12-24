package ir.sitophil.jafar

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan

/** Lightweight Markdown renderer for Persian chat bubbles (bold, italic, code, headings, lists). */
object Markdown {
    private val inline = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`|(?<![\\w*])\\*([^*\\s][^*]*?)\\*(?![\\w*])")

    fun render(md: String): CharSequence {
        val out = SpannableStringBuilder()
        var code = false
        for (raw in md.trim().lines()) {
            if (raw.trim().startsWith("```")) {
                code = !code
                if (code) out.append('\n')
                continue
            }
            if (code) {
                val start = out.length
                out.append(raw)
                out.setSpan(TypefaceSpan("monospace"), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(BackgroundColorSpan(0xFF0B1020.toInt()), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(ForegroundColorSpan(0xFF9FE8DD.toInt()), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.append('\n')
                continue
            }
            var line = raw
            if (line.trim().startsWith("|")) {
                if (line.replace(Regex("[|\\-: ]"), "").isEmpty()) continue
                line = line.trim().trim('|').split('|').joinToString("  •  ") { it.trim() }
            }
            val head = Regex("^#{1,6}\\s+(.*)").find(line)
            val start = out.length
            if (head != null) {
                addInline(out, head.groupValues[1])
            } else {
                val bullet = line.replace(Regex("^(\\s*)[-*+]\\s+"), "$1• ")
                addInline(out, bullet)
            }
            if (head != null) {
                out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(RelativeSizeSpan(1.18f), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            out.append('\n')
        }
        return out.trimEnd()
    }

    /** Markdown marker-free text suitable for TextToSpeech. */
    fun plain(md: String): String {
        return md
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("`([^`]+)`"), "$1")
            .replace(Regex("!?\\[([^\\]]*)]\\([^)]*\\)"), "$1")
            .replace(Regex("(?m)^#{1,6}\\s*"), "")
            .replace(Regex("(?m)^\\s*[-*+]\\s+"), "")
            .replace(Regex("(?m)^\\s*\\d+\\.\\s+"), "")
            .replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
            .replace(Regex("(?<![\\w*])\\*([^*\\s][^*]*?)\\*(?![\\w*])"), "$1")
            .replace(Regex("___(.+?)___"), "$1")
            .replace(Regex("__(.+?)__"), "$1")
            .replace(Regex("(?m)^\\s*\\|.*\\|\\s*$"), { m ->
                m.value.trim().trim('|').split('|').joinToString("، ") { it.trim() }
            })
            .replace(Regex("[ \\t]+"), " ")
            .trim()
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
                mono.isNotEmpty() -> {
                    span(out, mono, TypefaceSpan("monospace"))
                    out.setSpan(BackgroundColorSpan(0xFF0B1020.toInt()), out.length - mono.length, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(ForegroundColorSpan(0xFF9FE8DD.toInt()), out.length - mono.length, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                else -> span(out, italic, StyleSpan(Typeface.ITALIC))
            }
            last = m.range.last + 1
        }
        out.append(line.substring(last))
    }
}
