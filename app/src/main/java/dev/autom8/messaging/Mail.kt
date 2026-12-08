package dev.autom8.messaging

import android.content.Context
import dev.autom8.autom8
import java.util.Properties
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.Store
import javax.mail.Transport
import javax.mail.UIDFolder
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import javax.mail.search.AndTerm
import javax.mail.search.BodyTerm
import javax.mail.search.FlagTerm
import javax.mail.search.FromStringTerm
import javax.mail.search.OrTerm
import javax.mail.search.SearchTerm
import javax.mail.search.SubjectTerm

/**
 * Your own email account, straight from the phone: reading and searching over IMAP, sending over SMTP. No email app
 * in between and nothing goes through anyone else's server. The password (an "app password" for Gmail, Outlook,
 * iCloud and Yahoo) is kept encrypted with the app's other secrets.
 *
 * For automations: email.list, email.read, email.send, email.markRead, and the "New email" trigger.
 */
object Mail {
    const val PASSWORD = "mail.password"
    data class Account(val address: String, val user: String, val imapHost: String, val imapPort: Int, val smtpHost: String, val smtpPort: Int, val name: String = "")

    /** Servers for the common providers, from the address alone. Anything else: imap.<domain> / smtp.<domain>, which is right more often than not and can be edited. */
    fun preset(address: String): Account {
        val a = address.trim(); val domain = a.substringAfter('@', "").lowercase()
        fun acct(imap: String, smtp: String, port: Int = 587) = Account(a, a, imap, 993, smtp, port)
        return when {
            domain in setOf("gmail.com", "googlemail.com") -> acct("imap.gmail.com", "smtp.gmail.com")
            domain in setOf("outlook.com", "hotmail.com", "hotmail.co.uk", "live.com", "live.co.uk", "msn.com") -> acct("outlook.office365.com", "smtp-mail.outlook.com")
            domain.startsWith("yahoo.") || domain == "ymail.com" -> acct("imap.mail.yahoo.com", "smtp.mail.yahoo.com")
            domain in setOf("icloud.com", "me.com", "mac.com") -> acct("imap.mail.me.com", "smtp.mail.me.com")
            domain == "aol.com" -> acct("imap.aol.com", "smtp.aol.com")
            domain in setOf("gmx.com", "gmx.co.uk", "gmx.net") -> acct("imap.gmx.com", "mail.gmx.com")
            domain.startsWith("zoho.") -> acct("imap.zoho.com", "smtp.zoho.com")
            domain == "fastmail.com" -> acct("imap.fastmail.com", "smtp.fastmail.com")
            else -> acct("imap.$domain", "smtp.$domain")
        }
    }
    /** What the provider needs from you before a password works, in a sentence. */
    fun hint(address: String): String { val d = address.substringAfter('@', "").lowercase(); return when {
        d in setOf("gmail.com", "googlemail.com") -> "Gmail needs an app password, not your normal one: Google Account → Security → 2-Step Verification → App passwords. Make one called Autom8 and paste the 16 letters here."
        d in setOf("outlook.com", "hotmail.com", "hotmail.co.uk", "live.com", "live.co.uk", "msn.com") -> "Outlook needs an app password: account.microsoft.com → Security → Advanced security options → App passwords (two-step verification has to be on)."
        d.startsWith("yahoo.") -> "Yahoo needs an app password: Account security → Generate app password."
        d in setOf("icloud.com", "me.com", "mac.com") -> "iCloud needs an app-specific password: account.apple.com → Sign-In and Security → App-Specific Passwords."
        d in setOf("proton.me", "protonmail.com", "pm.me") -> "Proton Mail only allows this through its Bridge app on a computer, so it can't be reached from a phone."
        else -> "Use the password you'd put into any email app. If the provider has two-step sign-in, it will have an “app password” option for this."
    } }

    private fun db(c: Context) = c.autom8.db
    fun account(c: Context): Account? = (db(c).get("settings", "mail.account") as? Map<*, *>)?.let { m ->
        val address = m["address"]?.toString().orEmpty(); if (address.isBlank()) return null
        Account(address, m["user"]?.toString()?.ifBlank { null } ?: address, m["imapHost"].toString(), (m["imapPort"] as? Number)?.toInt() ?: 993, m["smtpHost"].toString(), (m["smtpPort"] as? Number)?.toInt() ?: 587, m["name"]?.toString().orEmpty()) }
    fun save(c: Context, a: Account, password: String?) {
        db(c).set("settings", "mail.account", mapOf("address" to a.address, "user" to a.user, "imapHost" to a.imapHost, "imapPort" to a.imapPort, "smtpHost" to a.smtpHost, "smtpPort" to a.smtpPort, "name" to a.name))
        if (!password.isNullOrBlank()) c.autom8.secrets.put(PASSWORD, password.replace(" ", ""))
        db(c).set("engine", "mail.lastUid", null)
    }
    fun remove(c: Context) { db(c).set("settings", "mail.account", null); runCatching { c.autom8.secrets.delete(PASSWORD) }; db(c).set("engine", "mail.lastUid", null) }
    fun ready(c: Context) = account(c) != null && c.autom8.secrets.getOrNull(PASSWORD) != null
    private fun need(c: Context): Pair<Account, String> { val a = account(c) ?: error("Email isn't set up yet: Settings → Email."); return a to (c.autom8.secrets.getOrNull(PASSWORD) ?: error("Email has no password saved: Settings → Email.")) }

    private fun plain(e: Throwable): String { val m = (e.message ?: e.javaClass.simpleName); return when {
        e is javax.mail.AuthenticationFailedException || m.contains("AUTHENTICATIONFAILED", true) || m.contains("Invalid credentials", true) || m.contains("Username and Password not accepted", true) -> "The email provider refused the password. Most need an app password rather than your normal one (Settings → Email explains where to get it)."
        m.contains("UnknownHost", true) || e.cause is java.net.UnknownHostException -> "Couldn't find the email server. Check the server names in Settings → Email, and that you're online."
        m.contains("timed out", true) || m.contains("timeout", true) -> "The email server didn't answer in time."
        else -> "Email problem: ${m.take(160)}" } }

    private fun <T> inbox(c: Context, folder: String, write: Boolean, block: (Folder, UIDFolder) -> T): T {
        val (a, pw) = need(c)
        val props = Properties().apply { put("mail.store.protocol", "imaps"); put("mail.imaps.host", a.imapHost); put("mail.imaps.port", a.imapPort.toString()); put("mail.imaps.ssl.enable", "true")
            put("mail.imaps.connectiontimeout", "15000"); put("mail.imaps.timeout", "25000"); put("mail.imaps.partialfetch", "true"); put("mail.imaps.fetchsize", "65536") }
        var store: Store? = null
        try {
            store = Session.getInstance(props).getStore("imaps"); store.connect(a.imapHost, a.imapPort, a.user, pw)
            val f = store.getFolder(folder.ifBlank { "INBOX" }); f.open(if (write) Folder.READ_WRITE else Folder.READ_ONLY)
            try { return block(f, f as UIDFolder) } finally { runCatching { f.close(false) } }
        } catch (e: IllegalStateException) { throw e } catch (e: Exception) { throw IllegalStateException(plain(e)) } finally { runCatching { store?.close() } }
    }

    private fun html(s: String) = s.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ").replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>|</li>"), "\n").replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace(Regex("[ \\t]+"), " ").replace(Regex("\\n\\s*\\n\\s*\\n+"), "\n\n").trim()
    /** The words of a message: the plain-text part when there is one, else the web version with its markup taken out. */
    private fun text(p: Part, depth: Int = 0): String {
        if (depth > 6) return ""
        return runCatching { when {
            p.isMimeType("text/plain") && !Part.ATTACHMENT.equals(p.disposition, true) -> p.content.toString()
            p.isMimeType("text/html") && !Part.ATTACHMENT.equals(p.disposition, true) -> html(p.content.toString())
            p.isMimeType("multipart/alternative") -> { val m = p.content as Multipart; val parts = (0 until m.count).map { m.getBodyPart(it) }
                (parts.firstOrNull { it.isMimeType("text/plain") } ?: parts.firstOrNull { it.isMimeType("text/html") } ?: parts.firstOrNull())?.let { text(it, depth + 1) }.orEmpty() }
            p.isMimeType("multipart/*") -> { val m = p.content as Multipart; (0 until m.count).map { text(m.getBodyPart(it), depth + 1) }.filter { it.isNotBlank() }.joinToString("\n") }
            else -> "" } }.getOrDefault("")
    }
    private fun attachments(p: Part, depth: Int = 0): List<String> = runCatching { if (depth > 6) emptyList() else if (p.isMimeType("multipart/*")) { val m = p.content as Multipart; (0 until m.count).flatMap { attachments(m.getBodyPart(it), depth + 1) } }
        else listOfNotNull(p.fileName?.takeIf { it.isNotBlank() }) }.getOrDefault(emptyList())
    private fun head(m: Message, uid: Long): Map<String, Any?> {
        val from = m.from?.firstOrNull() as? InternetAddress
        return mapOf("id" to uid.toString(), "from" to (from?.personal ?: from?.address ?: "").toString(), "fromAddress" to from?.address, "subject" to (m.subject ?: "(no subject)"), "time" to (m.receivedDate ?: m.sentDate)?.time, "unread" to !m.isSet(Flags.Flag.SEEN))
    }

    /** The newest messages first. args: unread (only unread), from, search (in the subject or the text), limit (default 10), folder. */
    fun list(c: Context, args: Map<String, Any?>): List<Map<String, Any?>> {
        val limit = ((args["limit"] as? Number)?.toInt() ?: 10).coerceIn(1, 40)
        val terms = ArrayList<SearchTerm>()
        if (args["unread"] == true) terms += FlagTerm(Flags(Flags.Flag.SEEN), false)
        (args["from"] as? String)?.takeIf { it.isNotBlank() }?.let { terms += FromStringTerm(it) }
        (args["search"] as? String)?.takeIf { it.isNotBlank() }?.let { terms += OrTerm(SubjectTerm(it), BodyTerm(it)) }
        return inbox(c, args["folder"]?.toString().orEmpty(), false) { f, u ->
            val found = if (terms.isEmpty()) { val n = f.messageCount; if (n == 0) emptyArray() else f.getMessages(maxOf(1, n - limit + 1), n) } else f.search(if (terms.size == 1) terms[0] else AndTerm(terms.toTypedArray()))
            val picked = found.takeLast(limit).reversed()
            f.fetch(picked.toTypedArray(), javax.mail.FetchProfile().apply { add(javax.mail.FetchProfile.Item.ENVELOPE); add(javax.mail.FetchProfile.Item.FLAGS); add(UIDFolder.FetchProfileItem.UID) })
            picked.map { m -> head(m, u.getUID(m)) + if (args["preview"] == true) mapOf("preview" to text(m).take(300)) else emptyMap() }
        }
    }
    /** One whole message by its id (from email.list or the trigger): adds text (up to 12,000 characters), to and attachments' names. Doesn't mark it read. */
    fun read(c: Context, id: String, folder: String = ""): Map<String, Any?> = inbox(c, folder, false) { _, u ->
        val m = u.getMessageByUID(id.trim().toLongOrNull() ?: error("That isn't an email id")) ?: error("That email isn't in the inbox any more")
        head(m, id.trim().toLong()) + mapOf("text" to text(m).take(12_000), "to" to m.allRecipients.orEmpty().mapNotNull { (it as? InternetAddress)?.address }, "attachments" to attachments(m), "messageId" to (m as? MimeMessage)?.messageID)
    }
    fun markRead(c: Context, id: String, read: Boolean = true): Map<String, Any?> = inbox(c, "", true) { _, u ->
        val m = u.getMessageByUID(id.trim().toLongOrNull() ?: error("That isn't an email id")) ?: error("That email isn't in the inbox any more"); m.setFlag(Flags.Flag.SEEN, read); mapOf("read" to read) }

    /** Sends a plain-text email from your address. [replyTo]: the id of a message this answers (threads it and fills in "Re:"). */
    fun send(c: Context, to: List<String>, subject: String, body: String, replyTo: String? = null): Map<String, Any?> {
        val (a, pw) = need(c)
        require(to.isNotEmpty() && to.all { Regex("[^@\\s]+@[^@\\s]+\\.[^@\\s]+").matches(it.trim()) }) { "Give the full email address to send to" }
        require(body.isNotBlank()) { "The email has no text" }
        val original = replyTo?.takeIf { it.isNotBlank() }?.let { runCatching { read(c, it) }.getOrNull() }
        val ssl = a.smtpPort == 465
        val props = Properties().apply { put("mail.smtp.host", a.smtpHost); put("mail.smtp.port", a.smtpPort.toString()); put("mail.smtp.auth", "true"); put("mail.smtp.connectiontimeout", "15000"); put("mail.smtp.timeout", "25000")
            if (ssl) put("mail.smtp.ssl.enable", "true") else { put("mail.smtp.starttls.enable", "true"); put("mail.smtp.starttls.required", "true") } }
        try {
            val session = Session.getInstance(props)
            val msg = MimeMessage(session).apply {
                setFrom(if (a.name.isBlank()) InternetAddress(a.address) else InternetAddress(a.address, a.name, "UTF-8"))
                setRecipients(Message.RecipientType.TO, to.map { InternetAddress(it.trim()) }.toTypedArray())
                setSubject(subject.ifBlank { original?.get("subject")?.toString()?.let { s -> if (s.startsWith("Re:", true)) s else "Re: $s" } ?: "(no subject)" }, "UTF-8")
                setText(body, "UTF-8"); sentDate = java.util.Date()
                (original?.get("messageId") as? String)?.let { setHeader("In-Reply-To", it); setHeader("References", it) }
            }
            session.getTransport("smtp").use { t: Transport -> t.connect(a.smtpHost, a.smtpPort, a.user, pw); t.sendMessage(msg, msg.allRecipients) }
            return mapOf("sent" to true, "to" to to, "subject" to msg.subject)
        } catch (e: IllegalStateException) { throw e } catch (e: Exception) { throw IllegalStateException(plain(e)) }
    }
    private inline fun <T> Transport.use(block: (Transport) -> T): T = try { block(this) } finally { runCatching { close() } }

    /** Signs in to both servers and says what happened, in a sentence. */
    fun test(c: Context): String {
        val n = runCatching { inbox(c, "", false) { f, _ -> f.messageCount } }.getOrElse { return it.message ?: "Couldn't sign in." }
        val (a, pw) = need(c)
        val ssl = a.smtpPort == 465
        val sendOk = runCatching { val props = Properties().apply { put("mail.smtp.host", a.smtpHost); put("mail.smtp.port", a.smtpPort.toString()); put("mail.smtp.auth", "true"); put("mail.smtp.connectiontimeout", "15000"); put("mail.smtp.timeout", "20000")
            if (ssl) put("mail.smtp.ssl.enable", "true") else put("mail.smtp.starttls.enable", "true") }
            Session.getInstance(props).getTransport("smtp").use { it.connect(a.smtpHost, a.smtpPort, a.user, pw) } }
        return if (sendOk.isSuccess) "Working: $n emails in the inbox, and sending is signed in too." else "Reading works ($n emails in the inbox), but sending doesn't: ${plain(sendOk.exceptionOrNull()!!)}"
    }

    // ------------------------------------------------------------ New mail

    @Volatile private var checking = false
    /** How often it looks for new mail, in minutes (5 by default; only while something is waiting on it). */
    fun every(c: Context) = ((db(c).get("settings", "mail.every") as? Number)?.toInt() ?: 5).coerceIn(2, 120)
    /**
     * From the engine clock. Only looks when something is waiting on new mail (an automation with the "New email"
     * trigger): otherwise it never connects by itself.
     */
    fun tick(c: Context) {
        if (checking || !ready(c)) return
        val wanted = dev.autom8.runtime.TriggerOptions.using(c, "email.received").isNotEmpty()
        if (!wanted) return
        val now = System.currentTimeMillis(); if (now - ((db(c).get("engine", "mail.checked") as? Number)?.toLong() ?: 0) < every(c) * 60_000L) return
        if (c.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork == null) return
        checking = true; db(c).set("engine", "mail.checked", now)
        Thread({ try { runCatching { check(c.applicationContext) }.onFailure { db(c).set("engine", "mail.error", it.message) } } finally { checking = false } }, "mail-check").start()
    }
    private fun check(c: Context) {
        val last = (db(c).get("engine", "mail.lastUid") as? Number)?.toLong()
        val fresh = inbox(c, "", false) { f, u ->
            val n = f.messageCount; if (n == 0) return@inbox emptyList<Map<String, Any?>>() to 0L
            val newest = f.getMessages(maxOf(1, n - 14), n)
            f.fetch(newest, javax.mail.FetchProfile().apply { add(javax.mail.FetchProfile.Item.ENVELOPE); add(javax.mail.FetchProfile.Item.FLAGS); add(UIDFolder.FetchProfileItem.UID) })
            val top = newest.maxOf { u.getUID(it) }
            // The first look only notes where the inbox is up to: mail that was already there isn't "new".
            (if (last == null) emptyList() else newest.filter { u.getUID(it) > last }.map { m -> head(m, u.getUID(m)) + mapOf("text" to text(m).take(4000)) }) to top
        }
        db(c).set("engine", "mail.lastUid", maxOf(fresh.second, last ?: 0)); db(c).set("engine", "mail.error", null)
        for (m in fresh.first) {
            dev.autom8.runtime.Scheduler.dispatch(c, "email.received", m, "mail:${m["id"]}")
        }
    }
    fun lastError(c: Context) = db(c).get("engine", "mail.error") as? String
}
