package com.example

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface UiState {
    object Idle : UiState
    object LoadingMetadata : UiState
    data class FileLoaded(val metadata: PdfMetadata) : UiState
    object Processing : UiState
    data class Error(val message: String) : UiState
}

class PdfCutterViewModel : ViewModel() {

    private val _uiState = MutableStateFlow<UiState>(UiState.Idle)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val _selectedFileUri = MutableStateFlow<Uri?>(null)
    val selectedFileUri: StateFlow<Uri?> = _selectedFileUri.asStateFlow()

    private val _pdfMetadata = MutableStateFlow<PdfMetadata?>(null)
    val pdfMetadata: StateFlow<PdfMetadata?> = _pdfMetadata.asStateFlow()

    private val _pastedText = MutableStateFlow("")
    val pastedText: StateFlow<String> = _pastedText.asStateFlow()

    private val _detectedRanges = MutableStateFlow<List<PageRange>>(emptyList())
    val detectedRanges: StateFlow<List<PageRange>> = _detectedRanges.asStateFlow()

    private val _isSingleCombinedMode = MutableStateFlow(false)
    val isSingleCombinedMode: StateFlow<Boolean> = _isSingleCombinedMode.asStateFlow()

    private val _splitResults = MutableStateFlow<List<GeneratedPdf>>(emptyList())
    val splitResults: StateFlow<List<GeneratedPdf>> = _splitResults.asStateFlow()

    fun updatePastedText(text: String) {
        _pastedText.value = text
    }

    fun toggleMode(isCombined: Boolean) {
        _isSingleCombinedMode.value = isCombined
    }

    fun selectFile(context: Context, uri: Uri) {
        _selectedFileUri.value = uri
        _uiState.value = UiState.LoadingMetadata
        _splitResults.value = emptyList()
        _detectedRanges.value = emptyList()
        _pastedText.value = ""

        viewModelScope.launch {
            val meta = withContext(Dispatchers.IO) {
                PdfSplitter.getMetadata(context, uri)
            }
            if (meta != null) {
                _pdfMetadata.value = meta
                _uiState.value = UiState.FileLoaded(meta)
            } else {
                _uiState.value = UiState.Error("فشل في قراءة بيانات ملف الـ PDF. يرجى التأكد من سلامة الملف.")
            }
        }
    }

    // Normalizes Eastern Arabic numerals to Western digits
    private fun normalizeArabicDigits(str: String): String {
        var result = str
        val arabicDigits = charArrayOf('٠', '١', '٢', '٣', '٤', '٥', '٦', '٧', '٨', '٩')
        for (i in 0..9) {
            result = result.replace(arabicDigits[i], ('0' + i).toChar())
        }
        return result
    }

    fun parseRanges() {
        val rawText = _pastedText.value
        if (rawText.isBlank()) return

        val normalized = normalizeArabicDigits(rawText)
        val lines = normalized.split("\n")
        val parsedList = mutableListOf<PageRange>()
        
        // This regex matches numbers separated by dashes, space, 'إلى', 'الى', or 'to'
        val rangeRegex = """(\d+)\s*[-–—إلىالىto\s]+\s*(\d+)""".toRegex()
        
        // Words to strip from labels to keep file names beautiful
        val wordsToStrip = listOf("من", "إلى", "الى", "صفحة", "صفحه", "ص", "to", "page", "p", "-")

        var generatedIndex = 1
        for (line in lines) {
            val trimmedLine = line.trim()
            if (trimmedLine.isEmpty()) continue

            val match = rangeRegex.find(trimmedLine)
            if (match != null) {
                val start = match.groupValues[1].toIntOrNull()
                val end = match.groupValues[2].toIntOrNull()
                
                if (start != null && end != null) {
                    // Extract remaining elements of the line as label
                    var label = trimmedLine.replace(match.value, "").trim()
                    
                    // Filter out introductory prepositions and symbols
                    label = label.split("""\s+""".toRegex())
                        .filter { word ->
                            val cleanWord = word.trim().lowercase()
                            cleanWord !in wordsToStrip && cleanWord.isNotEmpty()
                        }
                        .joinToString(" ")
                    
                    if (label.isEmpty()) {
                        label = "الجزء $generatedIndex"
                        generatedIndex++
                    }
                    
                    parsedList.add(PageRange(start, end, label))
                }
            }
        }

        if (parsedList.isNotEmpty()) {
            _detectedRanges.value = _detectedRanges.value + parsedList
            _pastedText.value = "" // clear inputs on success
        }
    }

    fun addManualRange(start: Int, end: Int, label: String) {
        val cleanLabel = label.trim().ifEmpty { "قسم ${_detectedRanges.value.size + 1}" }
        _detectedRanges.value = _detectedRanges.value + PageRange(start, end, cleanLabel)
    }

    fun updateRange(index: Int, start: Int, end: Int, label: String) {
        if (index in _detectedRanges.value.indices) {
            val updated = _detectedRanges.value.toMutableList()
            updated[index] = PageRange(start, end, label.trim().ifEmpty { "قسم ${index + 1}" })
            _detectedRanges.value = updated
        }
    }

    fun deleteRange(index: Int) {
        if (index in _detectedRanges.value.indices) {
            val updated = _detectedRanges.value.toMutableList()
            updated.removeAt(index)
            _detectedRanges.value = updated
        }
    }

    fun clearRanges() {
        _detectedRanges.value = emptyList()
    }

    fun performSplit(context: Context, outputDir: File) {
        val uri = _selectedFileUri.value ?: return
        val ranges = _detectedRanges.value
        if (ranges.isEmpty()) {
            _uiState.value = UiState.Error("يرجى تحديد أو كتابة نطاق صفحات واحد على الأقل.")
            return
        }

        _uiState.value = UiState.Processing

        viewModelScope.launch {
            if (_isSingleCombinedMode.value) {
                val combinedLabel = "ملف_مدمج_مستخرج"
                val result = withContext(Dispatchers.IO) {
                    PdfSplitter.splitIntoSingleCombined(context, uri, ranges, outputDir, combinedLabel)
                }
                if (result != null) {
                    _splitResults.value = listOf(result)
                    _pdfMetadata.value?.let {
                        _uiState.value = UiState.FileLoaded(it)
                    }
                } else {
                    _uiState.value = UiState.Error("حدث خطأ أثناء دمج واستخراج الصفحات.")
                }
            } else {
                val results = withContext(Dispatchers.IO) {
                    PdfSplitter.splitIntoMultiple(context, uri, ranges, outputDir)
                }
                if (results.isNotEmpty()) {
                    _splitResults.value = results
                    _pdfMetadata.value?.let {
                        _uiState.value = UiState.FileLoaded(it)
                    }
                } else {
                    _uiState.value = UiState.Error("حدث خطأ أثناء قص وتفريق الصفحات. يرجى مراجعة المدخلات.")
                }
            }
        }
    }

    fun resetState() {
        _uiState.value = UiState.Idle
        _selectedFileUri.value = null
        _pdfMetadata.value = null
        _pastedText.value = ""
        _detectedRanges.value = emptyList()
        _splitResults.value = emptyList()
    }
}
