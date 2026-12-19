package app.androidagent.runtime

import android.app.KeyguardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import app.androidagent.a11y.AgentAccessibilityService
import app.androidagent.agent.Agent
import app.androidagent.agent.DirectCommand
import app.androidagent.auth.ChatGptAuth
import app.androidagent.confirm.Confirmations
import app.androidagent.llm.ResponsesClient
import app.androidagent.mcp.McpClient
import app.androidagent.mcp.McpTools
import app.androidagent.routes.AppLinks
import app.androidagent.routes.RouteTools
import app.androidagent.store.Store
import app.androidagent.tools.BackgroundTools
import app.androidagent.tools.PhoneTools
import app.androidagent.voice.VoiceSessionService
import app.androidagent.widget.AgentWidget
import java.util.UUID

/**
 * The agent, owned by the app rather than a screen. Requests run inside [AgentService], so they keep going
 * when the app is closed or the phone is locked. Screens and the widget observe it; when nobody is looking,
 * results, questions and confirmations arrive as notifications.
 */
class AgentRuntime private constructor(context: Context) {

    interface Observer {
        fun onVoiceSessionEnded(message: String) {}
        fun onStart(request: String, fromVoice: Boolean) {}
        fun onStep(text: String) {}
        fun onAnswer(taskId: String?, text: String, fromVoice: Boolean) {}
        fun onError(taskId: String?, text: String) {}
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    val store: Store = Store.get(app)
    val auth = ChatGptAuth(app)
    val llm = ResponsesClient(app, auth)
    val agent: Agent

    private val observers = mutableListOf<Observer>()

    @Volatile internal var runId: String? = null
        private set
    val busy: Boolean get() = runId != null
    @Volatile var status: String = ""
        private set
    @Volatile private var current: String? = null

    /** Set by the main screen while it's on screen. */
    @Volatile var uiVisible = false

    init {
        val phoneTools = PhoneTools(app, store)
        val background = BackgroundTools(app, store)
        val mcpTools = McpTools(McpClient(app))
        val fastTools = listOf(AppLinks.tool(app), RouteTools.tool(app, store))
        agent = Agent(llm, { background.all + phoneTools.all + fastTools + mcpTools.tools() }, store)
        Confirmations.notifications = NotificationConfirmHost(app)
        Confirmations.userLooking = ::userLooking
        Confirmations.cancelled = { agent.cancelled }
    }

    fun addObserver(o: Observer) = synchronized(observers) { if (o !in observers) observers += o }
    fun removeObserver(o: Observer) = synchronized(observers) { observers -= o }
    private fun each(block: (Observer) -> Unit) {
        val list = synchronized(observers) { observers.toList() }
        main.post { list.forEach(block) }
    }

    /** True when the screen is on and unlocked, so an on-screen card can be seen. */
    fun userLooking(): Boolean {
        val pm = app.getSystemService(PowerManager::class.java)
        val km = app.getSystemService(KeyguardManager::class.java)
        return pm.isInteractive && !km.isKeyguardLocked && !km.isDeviceLocked
    }

    /** Reserve the single request slot before leaving the app. Only this session may supply its transcript. */
    @Synchronized
    fun startBackgroundVoice(): Boolean {
        if (busy || !uiVisible || !userLooking() || !Notifier.canNotify(app, ask = true)) return false
        val id = UUID.randomUUID().toString()
        runId = id
        status = "Switch apps or lock now, then speak"
        // Start both services while the user is still here. Starting a new one after the
        // transcript arrives from another app or the lock screen can be rejected by Android.
        if (AgentService.start(app, "Background command", status) && VoiceSessionService.start(app, id)) return true
        AgentService.stop(app)
        runId = null
        status = ""
        return false
    }

    internal fun awaitingVoice(id: String) = runId == id && current == null

    @Synchronized
    internal fun endBackgroundVoice(id: String, message: String) {
        if (!awaitingVoice(id)) return
        runId = null
        status = ""
        VoiceSessionService.stop(app)
        AgentService.stop(app)
        each { it.onVoiceSessionEnded(message) }
        if (message.isNotEmpty() && (!uiVisible || !userLooking())) Notifier.result(app, "Background mic", message)
    }

    /** Signed-out requests may only use the same local command parser as the agent. */
    @Synchronized
    fun submit(request: String, fromVoice: Boolean = false, voiceId: String? = null): Boolean {
        if (runId != voiceId || current != null) return false
        if ((voiceId != null || !auth.isSignedIn) && DirectCommand.parse(request) == null) {
            val message = if (voiceId != null) "Try ‘Call [name]’ or ‘WhatsApp [name] saying [message]’."
                else "Sign in for requests other than direct calls and WhatsApp messages."
            if (voiceId != null) endBackgroundVoice(voiceId, message) else Notifier.result(app, request, message)
            return false
        }
        val id = voiceId ?: UUID.randomUUID().toString()
        runId = id
        agent.prepare()
        current = request
        status = "Thinking"
        Confirmations.notificationsOnly = voiceId != null
        Confirmations.voiceEnabled = fromVoice && voiceId == null
        if (voiceId == null) AgentService.start(app, request) else AgentService.update(app, request, status)
        each { it.onStart(request, fromVoice) }
        AgentWidget.update(app)
        Thread({ run(request, fromVoice, id) }, "agent").start()
        return true
    }

    private fun run(request: String, fromVoice: Boolean, id: String) {
        agent.run(request, object : Agent.Listener {
            override fun onStep(text: String) {
                status = text
                AgentService.update(app, request, text)
                AgentWidget.update(app)
                each { it.onStep(text) }
                if (!uiVisible && !Confirmations.notificationsOnly) main.post {
                    AgentAccessibilityService.instance?.overlay?.let { o ->
                        if (runId == id && userLooking()) o.showStatus(text) { stop(id) }
                    }
                }
            }

            override fun onAnswer(text: String, allowSpeech: Boolean) = finish(text, error = false, allowSpeech)
            override fun onError(text: String) = finish(text, error = true)

            private fun finish(text: String, error: Boolean, allowSpeech: Boolean = false) {
                val taskId = agent.lastTaskId
                synchronized(this@AgentRuntime) {
                    runId = null
                    current = null
                    status = ""
                    AgentService.stop(app)
                }
                main.post { AgentAccessibilityService.instance?.overlay?.hideStatus() }
                if (CATCH_UP_REQUEST == request && !error) {
                    app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putString("briefing", text).putLong("briefing_at", System.currentTimeMillis()).apply()
                }
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString("last_request", request).putString("last_answer", text).apply()
                AgentWidget.update(app)
                // Nobody's looking at the app: the answer (or the agent's question) comes as a notification you can reply to.
                if (!uiVisible || !userLooking()) Notifier.result(app, request, text)
                // Don't speak or start a follow-up recording as telecom takes the microphone.
                if (error) each { it.onError(taskId, text) } else each { it.onAnswer(taskId, text, fromVoice && allowSpeech) }
            }
        })
    }

    @Synchronized
    fun stop(id: String? = runId) {
        if (id == null || runId != id) return
        if (awaitingVoice(id)) return endBackgroundVoice(id, "")
        agent.stop()
        status = "Stopping"
        AgentWidget.update(app)
    }

    fun currentRequest(): String? = current

    companion object {
        const val PREFS = "runtime"
        const val CATCH_UP_REQUEST = "Anything urgent? Catch me up."

        @Volatile private var instance: AgentRuntime? = null
        fun get(context: Context): AgentRuntime =
            instance ?: synchronized(this) { instance ?: AgentRuntime(context).also { instance = it } }
    }
}
