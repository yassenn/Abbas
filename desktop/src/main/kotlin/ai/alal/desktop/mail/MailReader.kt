package ai.alal.desktop.mail

import ai.alal.app.data.EmailAccount
import ai.alal.app.data.IngestedItemEntity
import ai.alal.app.data.PersonalSource
import ai.alal.app.net.NetworkPrivacy
import ai.alal.app.personal.OutlookAuth
import ai.alal.desktop.docs.Markup
import ai.alal.desktop.net.NetFeature
import ai.alal.desktop.net.NetworkGate
import ai.alal.desktop.net.NetworkRefusedException
import com.sun.mail.imap.IMAPFolder
import com.sun.mail.imap.IMAPMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.charset.Charset
import java.util.Date
import javax.mail.AuthenticationFailedException
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.Store
import javax.mail.UIDFolder
import javax.mail.internet.ContentType
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeUtility
import javax.mail.search.ComparisonTerm
import javax.mail.search.ReceivedDateTerm

/** Why mail could not be read, in words for the person. Never holds a password or what a server sent. */
class MailException(message: String) : Exception(message)

/** New mail of one account. [codes] messages held a one-time code and were left out. */
class MailSync(val items: List<IngestedItemEntity>, val account: EmailAccount, val codes: Int)

/**
 * Reads new INBOX mail over IMAP, as the Android app's EmailCollector does: the folder is opened
 * read-only, so nothing is marked read, moved or deleted. This is the only class that uses the
 * mail library, and the library gets its connection from the [NetworkGate]: it opens none itself.
 */
class MailReader(private val gate: () -> NetworkGate = { NetworkPrivacy.gate }, private val clock: () -> Long = System::currentTimeMillis) {

    /** Connects once to check the sign-in. @throws MailException when it does not work */
    suspend fun test(account: EmailAccount): Unit = connected(account) { _, _ -> }

    suspend fun sync(original: EmailAccount): MailSync = connected(original) { store, account ->
        val inbox = store.getFolder("INBOX") as IMAPFolder
        inbox.open(Folder.READ_ONLY)
        try {
            val validity = inbox.uidValidity
            val resume = validity == account.uidValidity && account.lastUid > 0
            val found: List<Message> = if (resume) {
                // "n:*" always returns at least the newest message; filtered below.
                inbox.getMessagesByUID(account.lastUid + 1, UIDFolder.LASTUID).filterNotNull()
            } else {
                inbox.search(ReceivedDateTerm(ComparisonTerm.GE, Date(clock() - FIRST_SYNC_MS))).toList()
            }
            val messages = found.takeLast(MAX_PER_ACCOUNT)
            var maxUid = if (resume) account.lastUid else 0
            var codes = 0
            val items = messages.mapNotNull { message ->
                val uid = inbox.getUID(message)
                if (resume && uid <= account.lastUid) return@mapNotNull null
                maxUid = maxOf(maxUid, uid)
                // Asks for the text without the server marking the message as read, whatever it makes of read-only.
                (message as? IMAPMessage)?.peek = true
                val item = toItem(account, validity, uid, message)
                // One-time codes are never stored, even encrypted.
                if (item == null) codes++
                item
            }
            if (!resume && messages.isEmpty()) maxUid = maxOf(maxUid, (inbox.uidNext - 1).coerceAtLeast(0))
            MailSync(items, account.copy(lastUid = maxUid, uidValidity = validity, lastError = null), codes)
        } finally {
            inbox.close(false)
        }
    }

    private suspend fun <T> connected(original: EmailAccount, work: (Store, EmailAccount) -> T): T =
        withContext(Dispatchers.IO + NetworkPrivacy.on(NetFeature.Email)) {
            try {
                val outlook = original.auth == EmailAccount.AUTH_OAUTH_MICROSOFT
                var password = original.secret
                var account = original
                if (outlook) {
                    val tokens = OutlookAuth.refresh(original.clientId ?: throw MailException("This account has no Microsoft client ID."), original.secret)
                    password = tokens.accessToken
                    // Microsoft may give a new sign-in token each time.
                    account = original.copy(secret = tokens.refreshToken)
                }
                val properties = gate().mailProperties(account.host, account.port)
                if (outlook) properties["mail.imap.auth.mechanisms"] = "XOAUTH2"
                val store = Session.getInstance(properties).getStore("imap")
                store.connect(NetworkGate.MAIL_PLACEHOLDER, account.port, account.email, password)
                try { work(store, account) } finally { runCatching { store.close() } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw explain(e, original)
            }
        }

    private fun explain(e: Exception, account: EmailAccount): MailException {
        val causes = generateSequence<Throwable>(e) { it.cause }.take(8).toList()
        causes.filterIsInstance<MailException>().firstOrNull()?.let { return it }
        causes.filterIsInstance<NetworkRefusedException>().firstOrNull()?.let { return MailException(it.message ?: "The connection was refused.") }
        return MailException(
            when {
                e is AuthenticationFailedException -> "${account.host} did not accept the sign-in for ${account.email}. Check the address and the app password."
                causes.any { it is javax.net.ssl.SSLException } -> "${account.host} could not prove who it is, or does not offer an encrypted connection on port ${account.port}."
                // What the sign-in service says when a sign-in has run out.
                e is IllegalStateException -> "Microsoft did not accept the saved sign-in. Remove the account and add it again."
                NetworkPrivacy.route.mode != NetworkPrivacy.OFF -> "${account.host} could not be reached. Check that your Tor or proxy route is up."
                else -> "${account.host} could not be reached. Check the server name, the port and the connection."
            }
        )
    }

    /** Null for a message with a one-time code. */
    private fun toItem(account: EmailAccount, validity: Long, uid: Long, message: Message): IngestedItemEntity? {
        val from = (message.from?.firstOrNull() as? InternetAddress)?.let { it.personal ?: it.address } ?: "Unknown sender"
        val subject = message.subject?.trim().orEmpty().ifBlank { "(no subject)" }
        val raw = try { textOf(message, 0) } catch (_: Exception) { "" }
        val body = raw.lines().filterNot { it.trimStart().startsWith(">") }.joinToString(" ").replace(Regex("\\s+"), " ").trim()
        if (MailRules.hasCode(subject, body)) return null
        return IngestedItemEntity(
            source = PersonalSource.EMAIL.name,
            sourceKey = "email:${account.id}:$validity:$uid",
            app = account.label,
            sender = from,
            title = subject,
            body = "Subject: $subject. ${body.take(MAX_BODY)}".trim(),
            timestamp = (message.receivedDate ?: message.sentDate ?: Date(clock())).time,
        )
    }

    /** Plain text of a message, preferring text/plain over HTML. Attachments are not read. */
    private fun textOf(part: Part, depth: Int): String {
        if (depth > 5) return ""
        return when {
            part.isMimeType("text/plain") -> read(part)
            part.isMimeType("text/html") -> htmlToText(read(part))
            part.isMimeType("multipart/*") -> {
                val multipart = part.content as Multipart
                val parts = (0 until multipart.count).map { multipart.getBodyPart(it) }
                parts.firstOrNull { it.isMimeType("text/plain") }?.let { textOf(it, depth + 1) }
                    ?: parts.asSequence().map { textOf(it, depth + 1) }.firstOrNull { it.isNotBlank() }
                    ?: ""
            }
            else -> ""
        }
    }

    /** The start of a text part: a message can be made as large as its sender likes, and only its first lines are kept. */
    private fun read(part: Part): String {
        val bytes = part.inputStream.use { it.readNBytes(MAX_PART_BYTES) }
        val charset = try {
            ContentType(part.contentType).getParameter("charset")?.let { Charset.forName(MimeUtility.javaCharset(it)) }
        } catch (_: Exception) {
            null
        }
        return String(bytes, charset ?: Charsets.UTF_8)
    }

    internal fun htmlToText(html: String): String = Markup.replaceTags(
        listOf("script", "style").fold(html, Markup::dropElement)
            .replace(Regex("(?i)<br\\s*/?>|</p>|</div>"), "\n")
    ) { " " }
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")

    private companion object {
        const val MAX_PER_ACCOUNT = 40
        const val MAX_BODY = 1_500
        const val MAX_PART_BYTES = 512 * 1024
        const val FIRST_SYNC_MS = 3L * 24 * 60 * 60 * 1000
    }
}

object MailRules {
    private const val WORDS = "(?:otp|one[- ]time (?:pass)?(?:code|password|pin)|verification code|security code|login code|sign[- ]?in code|passcode|2fa)"

    // The Android app's patterns for short messages (PersonalSummarizer).
    private val short = listOf(
        Regex("(?i)\\b$WORDS\\b"),
        Regex("(?i)\\bis your [\\w ]{0,25}code\\b"),
        Regex("(?i)\\bcode[: ]+\\d{4,8}\\b"),
    )

    // Mail is longer than a text message: there the code itself has to be near the words.
    private const val CODE = "\\b(?!(?:19|20)\\d\\d\\b)(?:\\d{4,8}|\\d{3}[- ]\\d{3})\\b"
    private val long = listOf(Regex("(?is)\\b$WORDS\\b.{0,160}?$CODE"), Regex("(?is)$CODE.{0,80}?\\b$WORDS\\b"))

    /** A message whose point is a one-time code. */
    fun hasCode(subject: String, body: String): Boolean =
        short.any { it.containsMatchIn(subject) } || (body.length < 300 && short.any { it.containsMatchIn(body) }) ||
            long.any { it.containsMatchIn(body) }
}
