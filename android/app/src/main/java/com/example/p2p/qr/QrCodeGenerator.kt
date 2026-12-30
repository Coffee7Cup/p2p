package com.example.p2p.qr

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.p2p.R
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.File
import java.io.FileOutputStream

object QrCodeGenerator {

    private const val QUIET_ZONE_MODULES = 2
    private const val LOGO_SIZE_RATIO = 0.20f
    private const val LOGO_PADDING_RATIO = 0.025f

    /**
     * Generates a high-error-correction QR code bitmap for [content] with the app logo
     * centered on a clean white background, preserving the quiet zone and high contrast
     * across both dark and light themes.
     */
    fun generateOnionQrBitmap(
        context: Context,
        content: String,
        sizePx: Int = 512
    ): Bitmap? {
        if (content.isBlank() || sizePx <= 0) return null

        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.H,
            EncodeHintType.MARGIN to QUIET_ZONE_MODULES,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )

        val bitMatrix = QRCodeWriter().encode(
            content,
            BarcodeFormat.QR_CODE,
            sizePx,
            sizePx,
            hints
        )

        val width = bitMatrix.width
        val height = bitMatrix.height
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                pixels[rowOffset + x] = if (bitMatrix[x, y]) Color.BLACK else Color.WHITE
            }
        }

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)

        drawCenteredLogo(context, bitmap)
        return bitmap
    }

    private fun drawCenteredLogo(context: Context, qrBitmap: Bitmap) {
        val drawable = ContextCompat.getDrawable(context, R.drawable.ic_logo) ?: return
        val canvas = Canvas(qrBitmap)

        val logoSize = (qrBitmap.width * LOGO_SIZE_RATIO).toInt()
        val padding = (qrBitmap.width * LOGO_PADDING_RATIO).toInt()
        val bgSize = logoSize + padding * 2

        val bgLeft = (qrBitmap.width - bgSize) / 2
        val bgTop = (qrBitmap.height - bgSize) / 2
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawRect(
            bgLeft.toFloat(),
            bgTop.toFloat(),
            (bgLeft + bgSize).toFloat(),
            (bgTop + bgSize).toFloat(),
            bgPaint
        )

        val logoLeft = bgLeft + padding
        val logoTop = bgTop + padding
        drawable.bounds = Rect(logoLeft, logoTop, logoLeft + logoSize, logoTop + logoSize)
        drawable.draw(canvas)
    }

    /**
     * Saves [bitmap] to the app cache directory and opens the Android share sheet.
     */
    fun shareQrBitmap(context: Context, bitmap: Bitmap, onionAddress: String) {
        val cacheDir = File(context.cacheDir, "qr_codes").apply { mkdirs() }
        val file = File(cacheDir, "onion_qr.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, onionAddress)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        context.startActivity(Intent.createChooser(shareIntent, "Share Onion QR Code"))
    }
}
