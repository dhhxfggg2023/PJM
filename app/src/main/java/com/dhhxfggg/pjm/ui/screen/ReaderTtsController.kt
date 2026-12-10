package com.dhhxfggg.pjm.ui.screen

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * 阅读器内置系统 TTS 听书控制器。
 *
 * 按段落逐段朗读，每段播完自动衔接下一非空段，并通知界面同步翻页/滚动。
 * 退出阅读器或关闭听书时必须调用 [release] 释放引擎，避免占用音频通道与服务连接。
 */
internal class ReaderTtsController(
    private val context: Context,
    private val onParagraphAdvance: (Int) -> Unit,
) {
    var active by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    var currentParagraph by mutableIntStateOf(0)
        private set
    var speechRate by mutableFloatStateOf(1.0f)
        private set
    var sleepMinutes by mutableIntStateOf(0)
        private set
    var errorMessage by mutableStateOf<String?>(null)
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var paragraphs: List<String> = emptyList()
    private var pendingStartParagraph: Int? = null

    fun bindBook(bookParagraphs: List<String>) {
        paragraphs = bookParagraphs
    }

    fun startOrToggle(fromParagraph: Int) {
        if (paragraphs.isEmpty()) return
        errorMessage = null
        if (!active) {
            active = true
            startAt(fromParagraph)
        } else if (playing) {
            pause()
        } else {
            resume()
        }
    }

    fun startAt(paragraphIndex: Int) {
        if (paragraphs.isEmpty()) return
        val next = findNextSpeakable(paragraphIndex.coerceIn(0, paragraphs.lastIndex)) ?: return
        currentParagraph = next
        active = true
        playing = true
        errorMessage = null
        ensureTts {
            speakCurrent()
        }
    }

    fun pause() {
        playing = false
        tts?.stop()
    }

    fun resume() {
        if (paragraphs.isEmpty()) return
        active = true
        playing = true
        errorMessage = null
        ensureTts {
            speakCurrent()
        }
    }

    fun stopAndClose() {
        playing = false
        active = false
        sleepMinutes = 0
        pendingStartParagraph = null
        tts?.stop()
    }

    fun previousParagraph() {
        if (paragraphs.isEmpty()) return
        val target = findPrevSpeakable((currentParagraph - 1).coerceAtLeast(0)) ?: 0
        startAt(target)
    }

    fun nextParagraph() {
        if (paragraphs.isEmpty()) return
        val target = findNextSpeakable((currentParagraph + 1).coerceAtMost(paragraphs.lastIndex))
        if (target != null) {
            startAt(target)
        } else {
            pause()
        }
    }

    fun cycleSpeed() {
        val speeds = listOf(0.8f, 1.0f, 1.25f, 1.5f, 2.0f)
        val curIdx = speeds.indexOfFirst { kotlin.math.abs(it - speechRate) < 0.05f }
        val nextRate = speeds[(curIdx + 1) % speeds.size]
        speechRate = nextRate
        tts?.setSpeechRate(nextRate)
        if (playing) {
            speakCurrent()
        }
    }

    fun cycleSleepTimer() {
        val options = listOf(0, 15, 30, 60)
        val idx = options.indexOf(sleepMinutes)
        sleepMinutes = options[(idx + 1) % options.size]
    }

    fun onSleepTimerExpired() {
        sleepMinutes = 0
        pause()
    }

    fun release() {
        playing = false
        active = false
        ttsReady = false
        pendingStartParagraph = null
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }

    private fun ensureTts(onReady: () -> Unit) {
        if (ttsReady && tts != null) {
            onReady()
            return
        }
        pendingStartParagraph = currentParagraph
        if (tts != null) return
        tts =
            TextToSpeech(context.applicationContext) { status ->
                mainHandler.post {
                    val engine = tts ?: return@post
                    if (status != TextToSpeech.SUCCESS) {
                        ttsReady = false
                        playing = false
                        errorMessage = "系统语音引擎初始化失败"
                        return@post
                    }
                    val langResult = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
                    if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                        engine.setLanguage(Locale.getDefault())
                    }
                    engine.setSpeechRate(speechRate)
                    engine.setOnUtteranceProgressListener(
                        object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) = Unit

                            override fun onDone(utteranceId: String?) {
                                val finishedIdx = utteranceId?.toIntOrNull() ?: return
                                mainHandler.post {
                                    if (!playing || finishedIdx != currentParagraph) return@post
                                    val next = findNextSpeakable(finishedIdx + 1)
                                    if (next != null) {
                                        currentParagraph = next
                                        onParagraphAdvance(next)
                                        speakCurrent()
                                    } else {
                                        playing = false
                                    }
                                }
                            }

                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                mainHandler.post {
                                    playing = false
                                    errorMessage = "语音朗读出错，请检查系统语音数据"
                                }
                            }

                            override fun onError(
                                utteranceId: String?,
                                errorCode: Int,
                            ) {
                                mainHandler.post {
                                    playing = false
                                    errorMessage = "语音朗读出错（错误码 $errorCode）"
                                }
                            }
                        },
                    )
                    ttsReady = true
                    if (playing) {
                        pendingStartParagraph?.let { currentParagraph = it }
                        pendingStartParagraph = null
                        onReady()
                    }
                }
            }
    }

    private fun speakCurrent() {
        val engine = tts ?: return
        if (!ttsReady) return
        val idx = currentParagraph
        val text = paragraphs.getOrNull(idx)?.trim().orEmpty()
        if (text.isEmpty()) {
            val next = findNextSpeakable(idx + 1)
            if (next != null) {
                currentParagraph = next
                onParagraphAdvance(next)
                speakCurrent()
            } else {
                playing = false
            }
            return
        }
        onParagraphAdvance(idx)
        engine.setSpeechRate(speechRate)
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, idx.toString())
    }

    private fun findNextSpeakable(start: Int): Int? {
        for (i in start.coerceAtLeast(0) until paragraphs.size) {
            if (paragraphs[i].isNotBlank()) return i
        }
        return null
    }

    private fun findPrevSpeakable(start: Int): Int? {
        for (i in start.coerceAtMost(paragraphs.lastIndex) downTo 0) {
            if (paragraphs[i].isNotBlank()) return i
        }
        return null
    }
}
