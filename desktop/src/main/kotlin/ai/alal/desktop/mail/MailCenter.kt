package ai.alal.desktop.mail

import ai.alal.app.data.EmailAccount
import ai.alal.app.data.IngestedItemEntity
import ai.alal.app.net.NetworkPrivacy
import ai.alal.app.personal.OutlookAuth
import ai.alal.desktop.chat.ChatController
import ai.alal.desktop.data.DesktopMailDao
import ai.alal.desktop.data.SettingsDao
import ai.alal.desktop.docs.EngineSummaryGenerator
import ai.alal.desktop.docs.Summaries
import ai.alal.desktop.net.NetFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** The accounts, passwords included, in the encrypted database (the Android app's EmailAccounts). */
class MailAccounts(private val store: SettingsDao) {
    fun all(): List<EmailAccount> = try {
        val list = JSONArray(store.all()[KEY] ?: "[]")
        (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            EmailAccount(
                id = o.getString("id"), label = o.getString("label"), email = o.getString("email"), host = o.getString("host"),
                port = o.getInt("port"), auth = o.getString("auth"), secret = o.getString("secret"),
                clientId = o.optString("clientId").ifEmpty { null }, lastUid = o.optLong("lastUid"),
                uidValidity = o.optLong("uidValidity"), lastError = o.optString("lastError").ifEmpty { null },
            )
        }
    } catch (_: org.json.JSONException) {
        emptyList()
    }

    @Synchronized
    fun upsert(account: EmailAccount) = save(all().let { list ->
        if (list.any { it.id == account.id }) list.map { if (it.id == account.id) account else it } else list + account
    })

    @Synchronized
    fun remove(id: String) = save(all().filterNot { it.id == id })

    private fun save(list: List<EmailAccount>) = store.put(KEY, JSONArray(list.map { a ->
        JSONObject().put("id", a.id).put("label", a.label).put("email", a.email).put("host", a.host).put("port", a.port)
            .put("auth", a.auth).put("secret", a.secret).put("clientId", a.clientId ?: "").put("lastUid", a.lastUid)
            .put("uidValidity", a.uidValidity).put("lastError", a.lastError ?: "")
    }).toString())

    private companion object {
        const val KEY = "email_accounts_json"
    }
}

/** An account as the screen shows it: without its password. */
data class MailAccountRow(val id: String, val label: String, val email: String, val host: String, val problem: String?)

/** The Outlook sign-in under way: the [code] the person types at [url] in their own browser. */
data class OutlookSignIn(val code: String? = null, val url: String? = null)

data class MailState(
    val accounts: List<MailAccountRow> = emptyList(),
    /** Stored mail, newest first. */
    val items: List<IngestedItemEntity> = emptyList(),
    /** What is going on, in words for the person. */
    val working: String? = null,
    val notice: String? = null,
    val problem: String? = null,
    val outlook: OutlookSignIn? = null,
    /** The summary that was written last in this run of the app. */
    val newSummary: Long? = null,
) {
    val unsummarized: Int get() = items.count { !it.summarized }
}

/**
 * Everything the Email screen does, without any UI. Mail is fetched only when the person asks,
 * kept in the encrypted database, and summarized by the model on this computer, never a cloud one.
 */
class MailCenter(
    private val store: DesktopMailDao,
    private val accounts: MailAccounts,
    private val summaries: Summaries,
    private val chat: ChatController,
    private val scope: CoroutineScope,
    private val reader: MailReader = MailReader(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Called when a summary was written, so that the Documents screen lists it. */
    private val onSummary: () -> Unit = {},
) {
    private val _state = MutableStateFlow(MailState())
    val state: StateFlow<MailState> = _state.asStateFlow()
    private var job: Job? = null

    init {
        scope.launch { refresh() }
    }

    /** Gmail with an app password, or any IMAP server. The sign-in is tried before it is saved. */
    fun addAccount(email: String, password: String, host: String, port: Int) = work("Checking ${email.trim()}…") {
        val address = email.trim()
        val account = EmailAccount(
            id = UUID.randomUUID().toString(), label = address.substringAfter('@'), email = address,
            host = host.trim(), port = port, secret = password,
        )
        reader.test(account)
        withContext(io) { accounts.upsert(account) }
        "Added $address."
    }

    /** Microsoft's device-code sign-in: no password reaches Alal, and no page opens by itself. */
    fun addOutlook(email: String, clientId: String) = work("Waiting for the sign-in at Microsoft…") {
        try {
            val address = email.trim()
            val id = clientId.trim()
            val tokens = withContext(NetworkPrivacy.on(NetFeature.Email)) {
                val code = OutlookAuth.startDeviceCode(id)
                _state.update { it.copy(outlook = OutlookSignIn(code.userCode, code.verificationUri)) }
                OutlookAuth.awaitTokens(id, code)
            }
            val account = EmailAccount(
                id = UUID.randomUUID().toString(), label = "Outlook", email = address, host = EmailAccount.OUTLOOK_HOST,
                auth = EmailAccount.AUTH_OAUTH_MICROSOFT, secret = tokens.refreshToken, clientId = id,
            )
            reader.test(account)
            withContext(io) { accounts.upsert(account) }
            "Added $address."
        } finally {
            _state.update { it.copy(outlook = null) }
        }
    }

    /** Removes an account and the mail that was read from it. Nothing changes on the server. */
    fun removeAccount(id: String) = work("Removing the account…") {
        withContext(io) { accounts.remove(id); store.deleteAccount(id) }
        "The account and its mail were removed from this computer."
    }

    fun check() = work("Checking for new mail…") {
        val list = withContext(io) { accounts.all() }
        var added = 0
        var codes = 0
        for (account in list) {
            try {
                val sync = reader.sync(account)
                withContext(io) {
                    added += store.insert(sync.items)
                    accounts.upsert(sync.account)
                }
                codes += sync.codes
            } catch (e: MailException) {
                withContext(io) { accounts.upsert(account.copy(lastError = e.message)) }
            }
        }
        (if (added == 0) "No new mail." else "$added new ${if (added == 1) "message" else "messages"}.") +
            if (codes == 0) "" else " $codes with a one-time code ${if (codes == 1) "was" else "were"} not stored."
    }

    /** Writes a summary of the mail that is in none yet, with the model on this computer. */
    fun summarize() {
        val pending = _state.value.items.filter { !it.summarized }.sortedBy { it.timestamp }.take(MAX_PER_SUMMARY)
        if (pending.isEmpty()) return
        val started = chat.runTask("Summarizing ${pending.size} ${if (pending.size == 1) "message" else "messages"}") { engine, model ->
            val id = summaries.ofMail(pending, EngineSummaryGenerator(engine, model.contextTokens))
            withContext(io) {
                store.markSummarized(pending.map { it.id })
                store.pruneSummarized(clock() - RETENTION_MS)
            }
            refresh()
            _state.update { it.copy(newSummary = id, notice = "The summary is saved with your documents.") }
            onSummary()
        }
        if (!started) _state.update { it.copy(problem = "Load a model on the Models screen first, or wait until it is free. Mail is only summarized on this computer.") }
    }

    /** Reads the lists again. */
    fun reload() { scope.launch { refresh() } }

    fun cancel() { job?.cancel() }

    fun dismiss() = _state.update { it.copy(notice = null, problem = null) }

    private fun work(label: String, block: suspend () -> String) {
        if (_state.value.working != null) return
        _state.update { it.copy(working = label, notice = null, problem = null) }
        job = scope.launch {
            var done: String? = null
            var problem: String? = null
            try {
                done = block()
            } catch (e: CancellationException) {
                _state.update { it.copy(working = null) }
                throw e
            } catch (e: Exception) {
                problem = if (e is MailException || e is ai.alal.desktop.net.NetworkRefusedException) e.message
                else "That did not work. Check the details and the connection, and try again."
            }
            refresh()
            _state.update { it.copy(working = null, notice = done, problem = problem) }
        }
    }

    private suspend fun refresh() {
        val (rows, items) = withContext(io) {
            accounts.all().map { MailAccountRow(it.id, it.label, it.email, it.host, it.lastError) } to store.recent(MAX_SHOWN)
        }
        _state.update { it.copy(accounts = rows, items = items) }
    }

    private companion object {
        const val MAX_SHOWN = 300
        const val MAX_PER_SUMMARY = 300
        const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000
    }
}
