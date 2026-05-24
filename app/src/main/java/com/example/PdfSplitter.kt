package com.example

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.lowagie.text.Document
import com.lowagie.text.pdf.PdfCopy
import com.lowagie.text.pdf.PdfReader
import java.io.File
import java.io.FileOutputStream

data class PageRange(
    val startPage: Int,
    val endPage: Int,
    val label: String
)

data class PdfMetadata(
    val name: String,
    val sizeString: String,
    val pageCount: Int
)

data class GeneratedPdf(
    val file: File,
    val label: String,
    val pageCount: Int,
    val sizeString: String
)

object PdfSplitter {

    fun getMetadata(context: Context, uri: Uri): PdfMetadata? {
        var name = "ملف_غير_معروف.pdf"
        var size = 0L

        // Get metadata from Uri resolver
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (cursor.moveToFirst()) {
                if (nameIndex != -1) {
                    name = cursor.getString(nameIndex)
                }
                if (sizeIndex != -1) {
                    size = cursor.getLong(sizeIndex)
                }
            }
        }

        try {
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                val reader = PdfReader(inputStream)
                try {
                    val pageCount = reader.numberOfPages
                    return PdfMetadata(
                        name = name,
                        sizeString = formatFileSize(size),
                        pageCount = pageCount
                    )
                } finally {
                    reader.close()
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return null
    }

    fun splitIntoMultiple(
        context: Context,
        sourceUri: Uri,
        ranges: List<PageRange>,
        outputDir: File
    ): List<GeneratedPdf> {
        val results = mutableListOf<GeneratedPdf>()
        
        // Ensure clean output directory
        if (!outputDir.exists()) {
            outputDir.mkdirs()
        } else {
            // Delete old files in this temporary directory
            outputDir.listFiles()?.forEach { it.delete() }
        }

        try {
            context.contentResolver.openInputStream(sourceUri)?.use { inputStream ->
                val reader = PdfReader(inputStream)
                try {
                    val totalPages = reader.numberOfPages
                    
                    for (range in ranges) {
                        val startPageNum = range.startPage.coerceIn(1, totalPages)
                        val endPageNum = range.endPage.coerceIn(1, totalPages)
                        
                        if (startPageNum > endPageNum) continue

                        val safeLabel = sanitizeFileName(range.label)
                        val outFile = File(outputDir, "$safeLabel.pdf")
                        
                        try {
                            val document = Document()
                            FileOutputStream(outFile).use { fos ->
                                val copy = PdfCopy(document, fos)
                                document.open()
                                
                                for (p in startPageNum..endPageNum) {
                                    val importedPage = copy.getImportedPage(reader, p)
                                    copy.addPage(importedPage)
                                }
                                
                                document.close()
                                copy.close()
                            }
                            
                            results.add(
                                GeneratedPdf(
                                    file = outFile,
                                    label = range.label,
                                    pageCount = (endPageNum - startPageNum + 1),
                                    sizeString = formatFileSize(outFile.length())
                                )
                            )
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                } finally {
                    reader.close()
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return results
    }

    fun splitIntoSingleCombined(
        context: Context,
        sourceUri: Uri,
        ranges: List<PageRange>,
        outputDir: File,
        combinedLabel: String
    ): GeneratedPdf? {
        if (!outputDir.exists()) {
            outputDir.mkdirs()
        } else {
            outputDir.listFiles()?.forEach { it.delete() }
        }

        try {
            context.contentResolver.openInputStream(sourceUri)?.use { inputStream ->
                val reader = PdfReader(inputStream)
                try {
                    val totalPages = reader.numberOfPages
                    
                    val safeLabel = sanitizeFileName(combinedLabel)
                    val outFile = File(outputDir, "$safeLabel.pdf")
                    var addedCount = 0
                    
                    try {
                        val document = Document()
                        FileOutputStream(outFile).use { fos ->
                            val copy = PdfCopy(document, fos)
                            document.open()
                            
                            for (range in ranges) {
                                val startPageNum = range.startPage.coerceIn(1, totalPages)
                                val endPageNum = range.endPage.coerceIn(1, totalPages)
                                
                                if (startPageNum > endPageNum) continue
                                
                                for (p in startPageNum..endPageNum) {
                                    val importedPage = copy.getImportedPage(reader, p)
                                    copy.addPage(importedPage)
                                    addedCount++
                                }
                            }
                            
                            document.close()
                            copy.close()
                        }
                        
                        if (addedCount > 0) {
                            return GeneratedPdf(
                                file = outFile,
                                label = combinedLabel,
                                pageCount = addedCount,
                                sizeString = formatFileSize(outFile.length())
                            )
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                } finally {
                    reader.close()
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return null
    }

    private fun sanitizeFileName(name: String): String {
        return name.replace("""[\\/:*?"<>|]""".toRegex(), "_")
            .replace("""\s+""".toRegex(), " ")
            .trim()
            .ifEmpty { "ملف_مستخرجة" }
    }

    private fun formatFileSize(bytes: Long): String {
        if (bytes <= 0) return "0 ب"
        val units = arrayOf("ب", "ك.ب", "م.ب", "ج.ب")
        val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt()
        return String.format(java.util.Locale.US, "%.2f %s", bytes / Math.pow(1024.0, digitGroups.toDouble()), units[digitGroups])
    }
}
