package ai.alal.app.personal

import android.content.Context
import ai.alal.app.BuildConfig
import ai.alal.app.data.EmailAccount
import ai.alal.app.data.IngestedItemEntity
import ai.alal.app.data.PersonalSource
import ai.alal.app.net.NetworkPrivacy
import com.sun.mail.imap.IMAPFolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Date
import java.util.Properties
import javax.mail.AuthenticationFailedException
import javax.mail.Folder
import javax.mail.Message
import javax.mail.MessagingException
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.UIDFolder
import javax.mail.internet.InternetAddress
import javax.mail.search.ComparisonTerm
import javax.mail.search.ReceivedDateTerm
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory

/**
 * Reads new INBOX mail over IMAP (read-only: nothing is marked read, moved or
 * deleted). Alal connects only to each account's own mail server.
 */
object EmailCollector {

    private const val MAX_PER_ACCOUNT = 40
    private const val MAX_BODY = 1_500
    private const val FIRST_SYNC_MS = 3L * 24 * 60 * 60 * 1000

    suspend fun collect(context: Context, settings: PersonalSettings): List<IngestedItemEntity> {
        if (!settings.emailEnabled) return emptyList()
        val store = EmailAccounts(context)
        val out = mutableListOf<IngestedItemEntity>()
        for (account in store.all()) {
            var current = account
            try {
                val (password, signedIn) = credentials(account)
                // Microsoft may replace the sign-in token on every use: keep the new one even
                // if reading the mail fails below.
                if (signedIn != account) store.update(signedIn)
                current = signedIn
                val (items, updated) = sync(signedIn, password)
                out += items
                settings.afterSave.whenSaved { store.update(updated) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (BuildConfig.DEBUG) android.util.Log.w("Personal", "Email sync failed: ${e.javaClass.simpleName}")
                store.update(current.copy(lastError = e.message ?: e.javaClass.simpleName))
            }
        }
        return out
    }

    /** Connects once to check the credentials. Returns null on success, else the error. */
    suspend fun test(account: EmailAccount): String? = withContext(Dispatchers.IO) {
        try {
            val (password, _) = credentials(account)
            open(account, password).close()
            null
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
    }

    private suspend fun credentials(account: EmailAccount): Pair<String, EmailAccount> =
        if (account.auth == EmailAccount.AUTH_OAUTH_MICROSOFT) {
            val tokens = OutlookAuth.refresh(account.clientId ?: error("Missing Microsoft client ID"), account.secret)
            tokens.accessToken to account.copy(secret = tokens.refreshToken)
        } else {
            account.secret to account
        }

    internal fun open(
        account: EmailAccount,
        password: String,
        route: NetworkPrivacy.Route = NetworkPrivacy.route,
        tls: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
        names: HostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
    ): javax.mail.Store {
        val props = Properties()
        // With Tor or a proxy on, the connection (and its TLS) is made by NetworkPrivacy so the
        // phone never looks the mail server's name up; the library then speaks plain "imap"
        // inside that TLS connection.
        val target = NetworkPrivacy.applyToMail(props, account.host, account.port, route, tls, names)
        val p = target.protocol
        props.apply {
            put("mail.store.protocol", p)
            put("mail.$p.host", target.host)
            put("mail.$p.port", account.port.toString())
            if (!target.proxied) {
                put("mail.$p.ssl.enable", "true")
                put("mail.$p.ssl.checkserveridentity", "true")
            }
            put("mail.$p.connectiontimeout", "15000")
            put("mail.$p.timeout", "30000")
            if (account.auth == EmailAccount.AUTH_OAUTH_MICROSOFT) {
                put("mail.$p.auth.mechanisms", "XOAUTH2")
            }
        }
        val store = Session.getInstance(props).getStore(p)
        try {
            store.connect(target.host, account.port, account.email, password)
        } catch (e: AuthenticationFailedException) {
            throw e
        } catch (e: MessagingException) {
            if (!target.proxied) throw e
            // The library's own message would name the placeholder address, not the server.
            val certificate = generateSequence<Throwable>(e) { it.cause }.take(8).any { it is SSLException }
            throw MessagingException(
                if (certificate) "The mail server's security certificate could not be checked, so nothing was sent."
                else "Could not reach the mail server through the proxy."
            )
        }
        return store
    }

    /**
     * The messages (oldest first) to read in this run. When continuing, the oldest ones: the
     * place to continue from is one number, so anything skipped before it would never be read.
     * A first sync has no such place and takes the newest.
     */
    internal fun <T> batch(found: List<T>, resume: Boolean, max: Int = MAX_PER_ACCOUNT): List<T> =
        if (resume) found.take(max) else found.takeLast(max)

    private suspend fun sync(account: EmailAccount, password: String): Pair<List<IngestedItemEntity>, EmailAccount> =
        withContext(Dispatchers.IO) {
            val store = open(account, password)
            try {
                val inbox = store.getFolder("INBOX") as IMAPFolder
                inbox.open(Folder.READ_ONLY)
                try {
                    val validity = inbox.uidValidity
                    val resume = validity == account.uidValidity && account.lastUid > 0
                    val found: List<Message> = if (resume) {
                        // "n:*" always returns at least the newest message; filter below.
                        inbox.getMessagesByUID(account.lastUid + 1, UIDFolder.LASTUID).filterNotNull()
                    } else {
                        inbox.search(ReceivedDateTerm(ComparisonTerm.GE, Date(System.currentTimeMillis() - FIRST_SYNC_MS))).toList()
                    }
                    val messages = batch(found, resume)

                    var maxUid = account.lastUid
                    val items = messages.mapNotNull { msg ->
                        val uid = inbox.getUID(msg)
                        if (resume && uid <= account.lastUid) return@mapNotNull null
                        maxUid = maxOf(maxUid, uid)
                        // One-time codes are never stored, even encrypted.
                        toItem(account, validity, uid, msg)?.takeUnless { PersonalSummarizer.isNoise(it) }
                    }
                    if (!resume && messages.isEmpty()) {
                        maxUid = maxOf(maxUid, (inbox.uidNext - 1).coerceAtLeast(0))
                    }
                    items to account.copy(lastUid = maxUid, uidValidity = validity, lastError = null)
                } finally {
                    inbox.close(false)
                }
            } finally {
                store.close()
            }
        }

    private fun toItem(account: EmailAccount, validity: Long, uid: Long, msg: Message): IngestedItemEntity? {
        val from = (msg.from?.firstOrNull() as? InternetAddress)?.let { it.personal ?: it.address } ?: "Unknown sender"
        val subject = msg.subject?.trim().orEmpty().ifBlank { "(no subject)" }
        val raw = try { textOf(msg, 0) } catch (_: Exception) { "" }
        val body = raw.lines().filterNot { it.trimStart().startsWith(">") }.joinToString(" ")
            .replace(Regex("\\s+"), " ").trim()
        return IngestedItemEntity(
            source = PersonalSource.EMAIL.name,
            sourceKey = "email:${account.id}:$validity:$uid",
            app = account.label,
            sender = from,
            title = subject,
            body = "Subject: $subject. ${body.take(MAX_BODY)}".trim(),
            timestamp = (msg.receivedDate ?: msg.sentDate ?: Date()).time
        )
    }

    /** Plain text of a message, preferring text/plain over HTML. */
    private fun textOf(part: Part, depth: Int): String {
        if (depth > 5) return ""
        return when {
            part.isMimeType("text/plain") -> part.content as? String ?: ""
            part.isMimeType("text/html") -> htmlToText(part.content as? String ?: "")
            part.isMimeType("multipart/*") -> {
                val mp = part.content as Multipart
                val parts = (0 until mp.count).map { mp.getBodyPart(it) }
                parts.firstOrNull { it.isMimeType("text/plain") }?.let { textOf(it, depth + 1) }
                    ?: parts.asSequence().map { textOf(it, depth + 1) }.firstOrNull { it.isNotBlank() }
                    ?: ""
            }
            else -> ""
        }
    }

    private fun htmlToText(html: String): String = html
        .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>"), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
}
