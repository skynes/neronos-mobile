package net.skynes.neronos

import com.f2p.neron.R
import io.livekit.android.LiveKit
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.participant.Participant
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.net.URI
import java.util.UUID
import java.util.concurrent.TimeUnit

internal class DragonRoom(private val context: DragonChatActivity, private val account: NeronAccountChat, private val ui: Listener) {
    interface Listener {
        fun allowed(): Boolean
        fun state(state: State)
        fun level(value: Float)
        fun caption(text: String)
        fun muted(value: Boolean)
        fun task(state: String)
        fun end()
    }

    enum class State { CONNECTING, LISTENING, USER, AGENT, THINKING, RECONNECTING, FAILED, STOPPING }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pending = AgentChat.CloudCall(context.requestSource())
    private val mic = Mutex()
    private var room: Room? = null
    private var request: Call? = null
    private var connected = false
    private var muted = false
    private var ending = false
    private val jobs = mutableSetOf<String>()
    var chatId: UUID? = null
        private set

    companion object {
        private val client by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).callTimeout(25, TimeUnit.SECONDS).build()
        }

        @JvmStatic fun endpoint(data: JSONObject): String {
            val url = URI(data.getString("livekit_url"))
            require(url.scheme == "wss" && url.host != null && url.userInfo == null && url.fragment == null)
            require(data.optString("transport", "livekit") == "livekit" && data.getString("token").isNotBlank())
            return url.toASCIIString()
        }
    }

    fun start() {
        if (!ui.allowed()) { fail(); return }
        scope.launch {
            try {
                val id = withContext(Dispatchers.IO) { account.ensureChat(pending, context.getString(R.string.dragon_call)) }
                chatId = id
                check(ui.allowed())
                val locale = context.resources.configuration.locales[0].toLanguageTag()
                val call = client.newCall(pending.trace.tag(account.voiceRequest(id, locale), "voice_session"))
                request = call
                val data = withContext(Dispatchers.IO) {
                    call.execute().use { response ->
                        check(response.isSuccessful)
                        val bytes = checkNotNull(response.body).byteStream().readNBytes(131073)
                        require(bytes.size <= 131072)
                        JSONObject(bytes.decodeToString())
                    }
                }
                request = null
                val url = endpoint(data)
                check(ui.allowed())
                val live = LiveKit.create(context.applicationContext)
                room = live
                scope.launch { live.events.collect { event -> if (room === live) receive(event, live) } }
                withTimeout(30000) { live.connect(url, data.getString("token")) }
                ensureActive()
                check(ui.allowed())
                mic.withLock { if (!muted) check(live.localParticipant.setMicrophoneEnabled(true)) }
                ensureActive()
                connected = true
                ui.muted(muted)
                ui.state(State.LISTENING)
                var ticks = 0
                while (isActive) {
                    if (++ticks % 10 == 0 && !ui.allowed()) { ui.end(); break }
                    ui.level(live.activeSpeakers.maxOfOrNull { if (muted && it === live.localParticipant) 0f else it.audioLevel } ?: 0f)
                    delay(80)
                }
            } catch (error: Exception) {
                if (isActive) fail()
            } catch (error: LinkageError) { fail() }
        }
    }

    fun microphone(off: Boolean) {
        val live = room ?: return
        scope.launch {
            try {
                mic.withLock {
                    if (!off) check(ui.allowed())
                    check(live.localParticipant.setMicrophoneEnabled(!off))
                    muted = off
                    if (connected) ui.muted(off)
                }
            } catch (error: Exception) { if (isActive) fail() }
        }
    }

    @OptIn(io.livekit.android.annotations.Beta::class)
    private fun receive(event: RoomEvent, live: Room) {
        when (event) {
            is RoomEvent.ActiveSpeakersChanged -> if (connected) ui.state(when {
                event.speakers.any { it !== live.localParticipant } -> State.AGENT
                !muted && event.speakers.contains(live.localParticipant) -> State.USER
                else -> State.LISTENING
            })
            is RoomEvent.TranscriptionReceived -> {
                val segments = event.transcriptionSegments
                val text = segments.joinToString("") { it.text }.trim()
                if (text.isEmpty()) return
                ui.caption(text.takeLast(400))
                if (event.participant === live.localParticipant && segments.all { it.final } && connected) ui.state(State.THINKING)
            }
            is RoomEvent.Reconnecting -> { connected = false; ui.state(State.RECONNECTING) }
            is RoomEvent.Reconnected -> { connected = true; ui.muted(muted); ui.state(State.LISTENING) }
            is RoomEvent.FailedToConnect -> fail()
            is RoomEvent.Disconnected -> if (ending || connected && event.error == null) ui.end() else fail()
            is RoomEvent.DataReceived -> if (event.topic == "neron.voice.control" && event.data.size <= 16384 &&
                (event.participant == null || event.participant?.kind == Participant.Kind.AGENT)) {
                val packet = runCatching { JSONObject(event.data.decodeToString()) }.getOrNull() ?: return
                val id = packet.optString("job_id")
                when (packet.optString("type")) {
                    "mute_microphone" -> microphone(true)
                    "end_call" -> if (!ending) {
                        ending = true
                        scope.launch { delay(2500); ui.end() }
                    }
                    "task_started" -> { jobs.add(id); ui.task("working") }
                    "task_completed" -> {
                        jobs.remove(id)
                        if (jobs.isEmpty()) ui.task(if (packet.optString("status") == "completed") "success" else "failure")
                    }
                }
            }
            else -> Unit
        }
    }

    private fun fail() {
        close()
        ui.state(State.FAILED)
    }

    fun close() {
        val live = room
        room = null
        connected = false
        scope.cancel()
        pending.cancel()
        request?.cancel()
        request = null
        live?.release()
    }
}
