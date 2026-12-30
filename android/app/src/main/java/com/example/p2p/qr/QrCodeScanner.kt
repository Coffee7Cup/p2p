package com.example.p2p.qr

import android.content.Context
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

object QrCodeScanner {

    /**
     * Extracts a candidate onion address from a scanned QR payload,
     * trimming whitespace and stripping optional URI prefixes or trailing slashes.
     */
    fun extractOnionAddress(rawValue: String): String {
        val trimmed = rawValue.trim()
        val withoutScheme = trimmed
            .removePrefix("tor://")
            .removePrefix("p2p://")
            .removePrefix("onion://")
        return withoutScheme.trimEnd('/').trim()
    }

    /**
     * Launches Google ML Kit Code Scanner for QR codes and delivers the extracted
     * payload to [onResult] or a human-readable error message to [onError].
     */
    fun scanOnionQrCode(
        context: Context,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()

        val scanner = GmsBarcodeScanning.getClient(context, options)
        scanner.startScan()
            .addOnSuccessListener { barcode ->
                val rawValue = barcode.rawValue
                if (rawValue.isNullOrBlank()) {
                    onError("Scanned QR code does not contain an onion address")
                } else {
                    onResult(extractOnionAddress(rawValue))
                }
            }
            .addOnFailureListener { exception ->
                onError(exception.message ?: "Failed to scan QR code")
            }
    }
}
