package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.download.FastDownloadEngine
import com.example.data.local.AppDatabase
import com.example.data.local.DownloadEntity
import com.example.data.model.MediaFormat
import com.example.data.model.QualityOption
import com.example.data.model.ResolvedMedia
import com.example.data.model.SocialPlatform
import com.example.data.model.ThemeMode
import com.example.data.network.MediaResolver
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import com.example.data.repository.DownloadRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface ResolveState {
    data object Idle : ResolveState
    data object Resolving : ResolveState
    data class Success(val media: ResolvedMedia) : ResolveState
    data class Error(val message: String) : ResolveState
}

data class HomeUiState(
    val linkInput: String = "",
    val detectedPlatform: SocialPlatform? = null,
    val resolveState: ResolveState = ResolveState.Idle,
    val selectedFormat: MediaFormat = MediaFormat.MP4,
    val selectedQualityId: String? = null,
    val snackbarMessage: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val database = AppDatabase.getInstance(application)
    private val preferencesRepository = UserPreferencesRepository(application)
    private val mediaResolver = MediaResolver()
    private val fastDownloadEngine = FastDownloadEngine(application)
    private val repository = DownloadRepository(
        dao = database.downloadDao(),
        resolver = mediaResolver,
        downloadEngine = fastDownloadEngine
    )

    val settings: StateFlow<UserSettings> = preferencesRepository.settingsFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = UserSettings()
        )

    val downloads: StateFlow<List<DownloadEntity>> = repository.downloadsFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    private val _homeState = MutableStateFlow(HomeUiState())
    val homeState: StateFlow<HomeUiState> = _homeState.asStateFlow()

    init {
        viewModelScope.launch {
            val prefs = preferencesRepository.settingsFlow.first()
            _homeState.update { it.copy(selectedFormat = prefs.defaultFormat) }
        }
    }

    fun onLinkChanged(newValue: String) {
        val extracted = MediaResolver.extractFirstUrl(newValue)
        val platform = extracted?.let { MediaResolver.detectPlatform(it) }
        _homeState.update {
            it.copy(
                linkInput = newValue,
                detectedPlatform = platform,
                resolveState = if (newValue.isBlank()) ResolveState.Idle else it.resolveState
            )
        }
    }

    fun clearLink() {
        _homeState.update {
            it.copy(
                linkInput = "",
                detectedPlatform = null,
                resolveState = ResolveState.Idle,
                selectedQualityId = null
            )
        }
    }

    fun pasteAndAnalyze(clipboardText: String?) {
        if (clipboardText.isNullOrBlank()) {
            showMessage("Papan klip kosong.")
            return
        }
        val extracted = MediaResolver.extractFirstUrl(clipboardText) ?: clipboardText.trim()
        onLinkChanged(extracted)
        analyzeLink(extracted)
    }

    fun handleIncomingShare(sharedText: String) {
        val extracted = MediaResolver.extractFirstUrl(sharedText) ?: sharedText.trim()
        if (extracted.isNotBlank()) {
            onLinkChanged(extracted)
            analyzeLink(extracted)
        }
    }

    fun analyzeLink(overrideUrl: String? = null) {
        val target = (overrideUrl ?: _homeState.value.linkInput).trim()
        if (target.isBlank()) {
            showMessage("Tempel tautan terlebih dahulu.")
            return
        }

        viewModelScope.launch {
            val currentSettings = preferencesRepository.settingsFlow.first()
            _homeState.update { it.copy(resolveState = ResolveState.Resolving) }

            val result = repository.resolveLink(target, currentSettings.customCobaltUrl)
            result.fold(
                onSuccess = { media ->
                    val preferredFormat = pickBestFormat(media, currentSettings.defaultFormat)
                    val defaultOption = pickDefaultOption(
                        media = media,
                        format = preferredFormat,
                        preferHd = currentSettings.preferHdNoWatermark
                    )
                    _homeState.update {
                        it.copy(
                            linkInput = media.originalUrl,
                            detectedPlatform = media.platform,
                            resolveState = ResolveState.Success(media),
                            selectedFormat = preferredFormat,
                            selectedQualityId = defaultOption?.id
                        )
                    }
                },
                onFailure = { error ->
                    _homeState.update {
                        it.copy(
                            resolveState = ResolveState.Error(
                                error.message ?: "Gagal menganalisis tautan. Periksa koneksi atau coba tautan lain."
                            )
                        )
                    }
                }
            )
        }
    }

    fun quickFastDownload() {
        val target = _homeState.value.linkInput.trim()
        if (target.isBlank()) {
            showMessage("Tempel tautan terlebih dahulu.")
            return
        }

        viewModelScope.launch {
            val currentSettings = preferencesRepository.settingsFlow.first()
            _homeState.update { it.copy(resolveState = ResolveState.Resolving) }

            val result = repository.resolveLink(target, currentSettings.customCobaltUrl)
            result.fold(
                onSuccess = { media ->
                    val preferredFormat = pickBestFormat(media, currentSettings.defaultFormat)
                    val bestOption = pickDefaultOption(
                        media = media,
                        format = preferredFormat,
                        preferHd = currentSettings.preferHdNoWatermark
                    )
                    _homeState.update {
                        it.copy(
                            linkInput = media.originalUrl,
                            detectedPlatform = media.platform,
                            resolveState = ResolveState.Success(media),
                            selectedFormat = preferredFormat,
                            selectedQualityId = bestOption?.id
                        )
                    }
                    if (preferredFormat == MediaFormat.IMAGE && media.imageOptions.size > 1) {
                        media.imageOptions.forEach { imgOpt ->
                            repository.startDownload(
                                media = media,
                                option = imgOpt,
                                multiThread = currentSettings.multiThreadFastDownload,
                                threadCount = currentSettings.threadCount
                            )
                        }
                        showMessage("Mengunduh cepat ${media.imageOptions.size} foto sekaligus...")
                    } else if (bestOption != null) {
                        repository.startDownload(
                            media = media,
                            option = bestOption,
                            multiThread = currentSettings.multiThreadFastDownload,
                            threadCount = currentSettings.threadCount
                        )
                        showMessage("Unduh cepat dimulai: ${bestOption.label}")
                    } else {
                        showMessage("Tidak ada stream tersedia untuk tautan ini.")
                    }
                },
                onFailure = { error ->
                    _homeState.update {
                        it.copy(
                            resolveState = ResolveState.Error(
                                error.message ?: "Gagal memulai unduhan cepat."
                            )
                        )
                    }
                }
            )
        }
    }

    fun selectFormat(format: MediaFormat) {
        val state = _homeState.value.resolveState
        if (state !is ResolveState.Success) {
            _homeState.update { it.copy(selectedFormat = format) }
            return
        }
        val defaultOpt = pickDefaultOption(
            media = state.media,
            format = format,
            preferHd = settings.value.preferHdNoWatermark
        )
        _homeState.update {
            it.copy(
                selectedFormat = format,
                selectedQualityId = defaultOpt?.id
            )
        }
    }

    fun selectQuality(optionId: String) {
        _homeState.update { it.copy(selectedQualityId = optionId) }
    }

    fun startSelectedDownload() {
        val state = _homeState.value.resolveState
        if (state !is ResolveState.Success) return
        val media = state.media
        val options = media.optionsFor(_homeState.value.selectedFormat)
        val chosen = options.firstOrNull { it.id == _homeState.value.selectedQualityId }
            ?: options.firstOrNull()
        if (chosen == null) {
            showMessage("Pilih kualitas unduhan yang tersedia.")
            return
        }
        val currentSettings = settings.value
        repository.startDownload(
            media = media,
            option = chosen,
            multiThread = currentSettings.multiThreadFastDownload,
            threadCount = currentSettings.threadCount
        )
        showMessage("Mengunduh ${chosen.label} (${chosen.fileExtension.uppercase()})...")
    }

    fun downloadAllImages() {
        val state = _homeState.value.resolveState
        if (state !is ResolveState.Success) return
        val media = state.media
        if (media.imageOptions.isEmpty()) return
        val currentSettings = settings.value
        media.imageOptions.forEach { opt ->
            repository.startDownload(
                media = media,
                option = opt,
                multiThread = currentSettings.multiThreadFastDownload,
                threadCount = currentSettings.threadCount
            )
        }
        showMessage("Mengunduh ${media.imageOptions.size} gambar sekaligus...")
    }

    fun cancelDownload(id: String) {
        repository.cancelDownload(id)
    }

    fun deleteHistoryItem(id: String) {
        viewModelScope.launch {
            repository.deleteHistoryItem(id)
        }
    }

    fun clearFinishedHistory() {
        viewModelScope.launch {
            repository.clearFinishedHistory()
            showMessage("Riwayat selesai dibersihkan.")
        }
    }

    fun consumeSnackbar() {
        _homeState.update { it.copy(snackbarMessage = null) }
    }

    fun showMessage(msg: String) {
        _homeState.update { it.copy(snackbarMessage = msg) }
    }

    fun updateDefaultFormat(format: MediaFormat) = viewModelScope.launch {
        preferencesRepository.setDefaultFormat(format)
    }

    fun updatePreferHdNoWatermark(enabled: Boolean) = viewModelScope.launch {
        preferencesRepository.setPreferHdNoWatermark(enabled)
    }

    fun updateMultiThread(enabled: Boolean) = viewModelScope.launch {
        preferencesRepository.setMultiThreadFastDownload(enabled)
    }

    fun updateThreadCount(count: Int) = viewModelScope.launch {
        preferencesRepository.setThreadCount(count)
    }

    fun updateAutoPaste(enabled: Boolean) = viewModelScope.launch {
        preferencesRepository.setAutoPasteClipboard(enabled)
    }

    fun updateCustomCobaltUrl(url: String) = viewModelScope.launch {
        preferencesRepository.setCustomCobaltUrl(url)
        showMessage("Server Cobalt diperbarui.")
    }

    fun updateThemeMode(mode: ThemeMode) = viewModelScope.launch {
        preferencesRepository.setThemeMode(mode)
    }

    private fun pickBestFormat(media: ResolvedMedia, userDefault: MediaFormat): MediaFormat {
        if (media.optionsFor(userDefault).isNotEmpty()) return userDefault
        return when {
            media.videoOptions.isNotEmpty() -> MediaFormat.MP4
            media.imageOptions.isNotEmpty() -> MediaFormat.IMAGE
            media.livePhotoOptions.isNotEmpty() -> MediaFormat.LIVE_PHOTO
            else -> MediaFormat.MP3
        }
    }

    private fun pickDefaultOption(
        media: ResolvedMedia,
        format: MediaFormat,
        preferHd: Boolean
    ): QualityOption? {
        val list = media.optionsFor(format)
        if (list.isEmpty()) return null
        return if (preferHd) {
            list.firstOrNull { it.isNoWatermark && it.isRecommended }
                ?: list.firstOrNull { it.isNoWatermark }
                ?: list.first()
        } else {
            list.lastOrNull { it.isNoWatermark } ?: list.last()
        }
    }
}
