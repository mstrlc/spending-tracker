package dev.spendingtracker.server.order

import jakarta.mail.FetchProfile
import jakarta.mail.Folder
import jakarta.mail.Multipart
import jakarta.mail.Part
import jakarta.mail.Session
import jakarta.mail.UIDFolder
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import jakarta.mail.search.ComparisonTerm
import jakarta.mail.search.ReceivedDateTerm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Date
import java.util.Properties
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.toJavaInstant
import kotlin.time.toKotlinInstant

/**
 * Where the order mailbox is: an IMAP server ([ssl] for IMAPS, the usual port 993), the login, the [folder] to read
 * (a Gmail label is a folder, e.g. "Shopping/Alza") and, optionally, the text the sender must contain ([from], e.g.
 * "alza.cz") so other mail in it is never read.
 */
class ImapSettings(
    val host: String,
    val port: Int = 993,
    val ssl: Boolean = true,
    val user: String,
    val password: String,
    val folder: String = "INBOX",
    val from: String? = null,
) {
    override fun toString() = "ImapSettings($user@$host:$port/$folder)"
}

/** The headers kept of an email: enough to tell who sent it, when, and which email it is. */
private val KEPT_HEADERS = listOf("From", "To", "Subject", "Date", "Message-ID")

/**
 * Reads order emails over IMAP, opening the folder read-only: nothing in the mailbox is marked, moved or deleted,
 * so which emails the app already has is kept in the database (by Message-ID). Only an email's text is downloaded
 * (its plain and HTML parts): attachments, such as the shop's terms as a PDF, never are. Each email is handed on as
 * soon as it's read, so a long first look back neither waits for the last email nor holds them all.
 */
class ImapOrderMailSource(private val settings: ImapSettings) : OrderMailSource {
    override val address: String get() = settings.user

    override suspend fun fetch(since: Instant, known: Set<String>, receive: suspend (FetchedMail) -> Unit) =
        withContext(Dispatchers.IO) {
            val protocol = if (settings.ssl) "imaps" else "imap"
            val props = Properties().apply {
                put("mail.store.protocol", protocol)
                put("mail.$protocol.connectiontimeout", "20000")
                put("mail.$protocol.timeout", "60000")
                put("mail.$protocol.writetimeout", "20000")
                if (settings.ssl) put("mail.imaps.ssl.checkserveridentity", "true")
            }
            val session = Session.getInstance(props)
            val store = session.getStore(protocol)
            store.connect(settings.host, settings.port, settings.user, settings.password)
            try {
                val folder = store.getFolder(settings.folder)
                folder.open(Folder.READ_ONLY)
                try {
                    // The sender is checked here rather than in the search: servers differ on matching part of an address.
                    val messages = folder.search(ReceivedDateTerm(ComparisonTerm.GE, Date.from(since.toJavaInstant())))
                    folder.fetch(
                        messages,
                        FetchProfile().apply {
                            add(FetchProfile.Item.ENVELOPE)
                            add(FetchProfile.Item.CONTENT_INFO)
                            add(UIDFolder.FetchProfileItem.UID)
                            add("Message-ID")
                        },
                    )
                    val from = settings.from?.lowercase()
                    for (message in messages) {
                        if (from != null && message.from.orEmpty().none { from in it.toString().lowercase() }) continue
                        val mime = message as? MimeMessage ?: continue
                        val headerId = mime.messageID?.trim()?.takeIf { it.isNotEmpty() }
                        if (headerId != null && headerId in known) continue
                        val raw = textOnly(mime, session)
                        val id = headerId ?: mailHash(raw)
                        if (id in known) continue
                        val received = (message.receivedDate ?: message.sentDate)?.toInstant()?.toKotlinInstant() ?: Clock.System.now()
                        receive(FetchedMail(id, received, raw))
                    }
                } finally {
                    folder.close(false)
                }
            } finally {
                store.close()
            }
        }
}

/**
 * [message] as MIME text with only its kept headers and its text parts (plain and HTML, in UTF-8): what an order
 * parser reads. Only those parts are downloaded.
 */
fun textOnly(message: MimeMessage, session: Session): String {
    val texts = mutableListOf<Part>()
    collectTextParts(message, texts)
    val copy = MimeMessage(session)
    for (name in KEPT_HEADERS) message.getHeader(name, null)?.let { copy.setHeader(name, it) }
    fun subtype(part: Part) = if (part.isMimeType("text/html")) "html" else "plain"
    when (texts.size) {
        0 -> copy.setText("", "utf-8")
        1 -> copy.setText(texts.single().content.toString(), "utf-8", subtype(texts.single()))
        else -> copy.setContent(
            MimeMultipart("alternative").apply {
                for (part in texts) addBodyPart(MimeBodyPart().apply { setText(part.content.toString(), "utf-8", subtype(part)) })
            },
        )
    }
    copy.saveChanges()
    // Saving gives the copy a new Message-ID; it's the original's.
    message.getHeader("Message-ID", null)?.let { copy.setHeader("Message-ID", it) } ?: copy.removeHeader("Message-ID")
    return ByteArrayOutputStream().also { copy.writeTo(it) }.toString(Charsets.UTF_8)
}

/** The text parts of [part] that aren't attachments, depth first. */
private fun collectTextParts(part: Part, into: MutableList<Part>) {
    when {
        Part.ATTACHMENT.equals(part.disposition, ignoreCase = true) -> Unit
        part.isMimeType("multipart/*") -> {
            val multipart = part.content as Multipart
            for (i in 0 until multipart.count) collectTextParts(multipart.getBodyPart(i), into)
        }
        part.isMimeType("text/html") || part.isMimeType("text/plain") -> into += part
        part.isMimeType("message/rfc822") -> collectTextParts(part.content as Part, into)
    }
}
