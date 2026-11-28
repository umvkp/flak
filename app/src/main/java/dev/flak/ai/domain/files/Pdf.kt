package dev.flak.ai.domain.files

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import androidx.core.graphics.withTranslation
import java.io.ByteArrayOutputStream

/**
 * A PDF of [blocks], drawn by Android's own [PdfDocument] (Skia): text is set in the system font (Roboto/Noto — Cyrillic,
 * Greek and emoji included) and embedded as text, so it can be selected and searched. A4, 1.5 cm margins; a block taller
 * than what is left of a page goes on line by line, a table row moves to the next page whole.
 */
object Pdf {
    private const val WIDTH = 595
    private const val HEIGHT = 842
    private const val MARGIN = 42f

    fun write(blocks: List<Block>): ByteArray {
        val doc = PdfDocument()
        val content = WIDTH - 2 * MARGIN
        try {
            var pageNo = 0
            var page: PdfDocument.Page? = null
            var y = MARGIN
            fun newPage() {
                page?.let(doc::finishPage)
                page = doc.startPage(PdfDocument.PageInfo.Builder(WIDTH, HEIGHT, ++pageNo).create())
                y = MARGIN
            }
            fun room() = HEIGHT - MARGIN - y
            newPage()
            fun paint(size: Float, bold: Boolean = false, mono: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = size
                color = Color.BLACK
                typeface = Typeface.create(if (mono) Typeface.MONOSPACE else Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
            }
            fun layout(text: CharSequence, p: TextPaint, width: Int) =
                StaticLayout.Builder.obtain(text, 0, text.length, p, width.coerceAtLeast(1)).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.15f).setIncludePad(false).build()
            /** Draws [l] at [x], over as many pages as it needs, line by line. */
            fun draw(l: StaticLayout, x: Float, after: Float, background: Int? = null) {
                var line = 0
                while (line < l.lineCount) {
                    if (room() < l.getLineBottom(line) - l.getLineTop(line)) newPage()
                    var last = line
                    while (last + 1 < l.lineCount && l.getLineBottom(last + 1) - l.getLineTop(line) <= room()) last++
                    val top = l.getLineTop(line).toFloat()
                    val height = l.getLineBottom(last) - top
                    val canvas = page!!.canvas
                    background?.let { c -> canvas.drawRect(x - 4, y - 2, x + l.width + 4, y + height + 2, Paint().apply { color = c }) }
                    canvas.withTranslation(x, y - top) {
                        clipRect(0f, top, l.width.toFloat(), top + height)
                        l.draw(this)
                    }
                    y += height
                    line = last + 1
                }
                y += after
            }
            blocks.forEach { b ->
                when (b) {
                    is Block.Heading -> {
                        val size = listOf(20f, 17f, 15f, 13.5f, 12.5f, 11.5f)[b.level.coerceIn(1, 6) - 1]
                        y += 6
                        draw(layout(spanned(b.text), paint(size, bold = true), content.toInt()), MARGIN, 6f)
                    }
                    is Block.Paragraph -> draw(layout(spanned(b.text), paint(11f), content.toInt()), MARGIN, 7f)
                    is Block.Quote -> {
                        val l = layout(spanned(b.text), paint(11f).apply { color = Color.DKGRAY; typeface = Typeface.create(Typeface.DEFAULT, Typeface.ITALIC) }, (content - 18).toInt())
                        val start = y
                        val startPage = pageNo
                        draw(l, MARGIN + 18, 7f)
                        if (startPage == pageNo) page!!.canvas.drawRect(MARGIN + 4, start, MARGIN + 7, y - 7, Paint().apply { color = Color.LTGRAY })
                    }
                    is Block.Code -> draw(layout(b.text.replace("\t", "    "), paint(9.5f, mono = true), (content - 8).toInt()), MARGIN + 4, 9f, background = Color.rgb(243, 243, 243))
                    Block.Rule -> {
                        if (room() < 12) newPage()
                        page!!.canvas.drawLine(MARGIN, y + 4, WIDTH - MARGIN, y + 4, Paint().apply { color = Color.GRAY; strokeWidth = 0.7f })
                        y += 12
                    }
                    is Block.Item -> {
                        val indent = 14f * b.depth.coerceIn(0, 8)
                        val mark = b.checked?.let { if (it) "☑" else "☐" } ?: if (b.ordered) "${b.number}." else "•"
                        val l = layout(SpannableStringBuilder(mark).append('\t').append(spanned(b.text)), paint(11f), (content - indent).toInt())
                        draw(l, MARGIN + indent, 3f)
                    }
                    is Block.Table -> {
                        val columns = maxOf(b.header.size, b.rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
                        val cellWidth = content / columns
                        val border = Paint().apply { color = Color.GRAY; style = Paint.Style.STROKE; strokeWidth = 0.6f }
                        (listOf(b.header) + b.rows).forEachIndexed { r, row ->
                            val cells = (0 until columns).map { c -> layout(spanned(row.getOrNull(c).orEmpty()), paint(9.5f, bold = r == 0), (cellWidth - 8).toInt().coerceAtLeast(1)) }
                            val height = (cells.maxOf { it.height } + 8).toFloat()
                            if (room() < height) newPage()
                            val canvas = page!!.canvas
                            cells.forEachIndexed { c, l ->
                                val x = MARGIN + c * cellWidth
                                canvas.drawRect(x, y, x + cellWidth, y + height, border)
                                canvas.withTranslation(x + 4, y + 4) { l.draw(this) }
                            }
                            y += height
                        }
                        y += 9
                    }
                }
            }
            page?.let(doc::finishPage)
            return ByteArrayOutputStream().also { doc.writeTo(it) }.toByteArray()
        } finally {
            doc.close()
        }
    }

    private fun spanned(runs: List<Run>): CharSequence {
        val out = SpannableStringBuilder()
        runs.forEach { r ->
            val start = out.length
            out.append(r.text)
            val end = out.length
            if (start == end) return@forEach
            fun span(what: Any) = out.setSpan(what, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            when {
                r.bold && r.italic -> span(StyleSpan(Typeface.BOLD_ITALIC))
                r.bold -> span(StyleSpan(Typeface.BOLD))
                r.italic -> span(StyleSpan(Typeface.ITALIC))
            }
            if (r.code) { span(TypefaceSpan("monospace")); span(BackgroundColorSpan(Color.rgb(238, 238, 238))) }
            if (r.strike) span(StrikethroughSpan())
            if (r.link.isNotBlank()) { span(UnderlineSpan()); span(ForegroundColorSpan(Color.rgb(5, 99, 193))) }
        }
        return out
    }
}
