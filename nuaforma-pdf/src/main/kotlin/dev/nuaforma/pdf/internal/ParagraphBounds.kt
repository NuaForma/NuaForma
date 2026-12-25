package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*

/** Signed indentation may enter the margins, but never extend the text frame off the physical page. */
internal object ParagraphBounds {

    fun hasRightOverhang(paragraph: PdfParagraph, page: PdfPage): Boolean =
        -paragraph.format.rightIndent > page.margins.right + .001f

    private fun admitsRightOverhang(paragraph: PdfParagraph, amount: Float): Boolean = amount in .001f..72f &&
        paragraph.format.alignment == PdfAlignment.LEFT && paragraph.format.textDirection == null &&
        paragraph.pageOffset == null && paragraph.borders == null && paragraph.background == null && paragraph.lines.isEmpty() &&
        paragraph.contents == null && paragraph.listLabel == null && paragraph.anchoredImages.isEmpty() &&
        paragraph.runs.all { run -> run is PdfLineBreak || run is PdfTextRun && run.navigation == null &&
            run.style.background == null && !run.style.underline && !run.style.strikethrough }

    fun check(paragraph: PdfParagraph, page: PdfPage, allowFlowRightOverhang: Boolean = false,
              leftClearance: Float = 0f, rightClearance: Float = 0f) {
        val format = paragraph.format
        val rightToLeft = format.textDirection == PdfTextDirection.RIGHT_TO_LEFT
        val firstLineOverhang = minOf(0f, format.firstLineIndent)
        val left = page.margins.left + format.leftIndent + if (rightToLeft) 0f else firstLineOverhang
        val right = page.width - page.margins.right - format.rightIndent - if (rightToLeft) firstLineOverhang else 0f
        val allowed = allowFlowRightOverhang && admitsRightOverhang(paragraph, right - page.width)
        if (left < -leftClearance - .001f || right > page.width + rightClearance + .001f && !allowed || right <= left)
            throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, "Paragraph indentation exceeds the physical page")
    }
}
