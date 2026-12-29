package com.vladimir.messenger.ui.screens.call

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vladimir.messenger.data.call.CallManager
import com.vladimir.messenger.data.call.CallStateMachine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Экран звонка: обёртка над синглтоном CallManager (сам звонок живёт глобально,
 * переживает навигацию — как в любом мессенджере).
 *
 * Маршрут call?peerId=…&peerName=… с заполненным peerId = исходящий: экран сам
 * стартует звонок один раз. Пустой peerId = нас позвали на входящий, машина уже
 * звонит — только показываем.
 */
@HiltViewModel
class CallViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val callManager: CallManager,
) : ViewModel() {

    private val peerId: String = savedStateHandle.get<String>("peerId").orEmpty()
    private val peerName: String = savedStateHandle.get<String>("peerName").orEmpty().let { raw ->
        runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
    }
    private val video: Boolean = savedStateHandle.get<String>("video") == "1"
    private var autoStarted = false

    val uiState: StateFlow<CallManager.CallUiState> = callManager.uiState
    val remoteVideo: StateFlow<ByteArray?> = callManager.remoteVideo

    /**
     * Команды звонка — НЕ на главном потоке (диаг 2026-12-28, @server7: нажатие
     * видеозвонка уронило интерфейс в ANR «приложение не отвечает»). Старт
     * звонка синхронно делает JNI в ядро, биндит сокеты, создаёт AudioTrack и
     * стартует AudioRecord; тикер менеджера и так на Default, а экран звал
     * команды с главного (LaunchedEffect/клики). На слабых телефонах сумма
     * этих блокировок на главном потоке — секунды. Состояние UI — StateFlow,
     * ему поток не важен.
     */
    /** Разовый автозапуск исходящего звонка при создании экрана. */
    fun ensureStarted() {
        if (autoStarted) return
        autoStarted = true
        if (peerId.isBlank()) return
        if (callManager.uiState.value.phase == CallStateMachine.Phase.IDLE) {
            // NonCancellable: как раньше, старт доводится даже при мгновенном
            // уходе с экрана (менеджер глобален, звонок не привязан к VM).
            viewModelScope.launch(Dispatchers.IO + NonCancellable) {
                callManager.startOutgoing(peerId, peerName, video = video)
            }
        }
    }

    fun accept() = command {
        callManager.accept()
    }

    fun hangupOrReject() = command {
        callManager.hangupOrReject()
    }

    fun toggleMute() = command {
        callManager.toggleMute()
    }

    fun toggleSpeaker() = command {
        callManager.toggleSpeaker()
    }

    fun toggleCamera() = command {
        callManager.toggleCamera()
    }

    fun micDenied() = command {
        callManager.onMicPermissionDenied()
    }

    /** Кадры камеры уже приходят с потока анализатора — лишняя корутина на каждый кадр не нужна. */
    fun sendVideoFrame(packed: ByteArray) = callManager.sendVideoFrame(packed)

    fun setScreenSharing(on: Boolean) = command {
        callManager.setScreenSharing(on)
    }

    fun setCaptions(on: Boolean) = command {
        callManager.setCaptions(on)
    }

    fun setVoiceEffect(effect: com.vladimir.messenger.data.voice.VoiceEffect) = command {
        callManager.setVoiceEffect(effect)
    }

    private fun command(block: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO + NonCancellable) { block() }
    }

    /** Строки живого текста звонка. */
    val captionLines = callManager.captionLines

    /** Режим отправителя видео по потерям у собеседника (интервал/качество JPEG). */
    val videoAdaptationState = callManager.videoAdaptation.state
}
