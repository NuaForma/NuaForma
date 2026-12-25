package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.PdfAnchoredImage
import dev.nuaforma.pdf.PdfPage

internal fun clipAnchoredPicture(anchor: PdfAnchoredImage, left: Float, top: Float, page: PdfPage,
                           foreground: Boolean, pageY: Boolean): PositionedImage? {
    val image = anchor.image
    if (anchor.outline != null) return null
    val cropLeft = (-left).coerceAtLeast(0f)
    val cropTop = (-top).coerceAtLeast(0f)
    val cropRight = (left + image.width - page.width).coerceAtLeast(0f)
    val cropBottom = (top + image.height - page.height).coerceAtLeast(0f)
    if (image.width - cropLeft - cropRight < 1f || image.height - cropTop - cropBottom < 1f) return null
    val visible = image.withPhysicalCrop(cropLeft, cropTop, cropRight, cropBottom)
    return PositionedImage(visible, left + cropLeft, top + cropTop, foreground = foreground, pageY = pageY,
        drawingOrder = anchor.drawingOrder, link = anchor.link)
}
