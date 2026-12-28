package org.oceanlive.nova.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** [numbers]: what each is called ("Mobile") and the number. */
data class Person(val name: String, val numbers: List<Pair<String, String>>, val starred: Boolean) { override fun toString() = "person" }
/** One call that was, or the last of [times] with the same number in a row. [number] "": hidden. */
data class Recent(val name: String?, val number: String, val kind: Kind, val at: Long?, val times: Int) {
    enum class Kind { IN, OUT, MISSED, DECLINED }
    override fun toString() = "recent"
}

/** Pure: how the lists are made of what the car stored of the phone (PhoneBookTest). */
object BookRules {
    /** Where the car keeps a phone's contacts: an account of this kind, named by the phone's address. */
    const val ACCOUNT_TYPE = "com.android.bluetooth.pbapsink"
    const val QUICK = 4
    const val RECENTS = 30
    /** The phone has this long after it connected to send something. */
    const val WAIT_MS = 60_000L
    const val ASK_PHONE = "Allow contacts for the car in your phone's Bluetooth settings, then tap Read again"

    data class Row(val person: Long, val name: String, val label: String, val number: String, val starred: Boolean)

    fun people(rows: List<Row>): List<Person> = rows.filter { it.number.isNotBlank() }.groupBy { it.person }.values.map { r ->
        Person(r.first().name.ifBlank { r.first().number }, r.distinctBy { digits(it.number) }.map { it.label to it.number }, r.any { it.starred })
    }.sortedBy { it.name.lowercase() }

    fun kind(type: Int): Recent.Kind = when (type) { 2 -> Recent.Kind.OUT; 3 -> Recent.Kind.MISSED; 5, 6 -> Recent.Kind.DECLINED; else -> Recent.Kind.IN }

    /** Android writes "-1" and its like for a hidden number. */
    fun number(stored: String?): String = stored?.takeUnless { it.isBlank() || Regex("-\\d").matches(it) } ?: ""

    /** The newest first; calls with the same number one after the other are one row. Hidden ones stay apart: nobody knows whether they are the same. */
    fun joined(calls: List<Recent>): List<Recent> = calls.fold(emptyList()) { out, c ->
        val last = out.lastOrNull()
        if (last != null && c.number.isNotEmpty() && digits(last.number) == digits(c.number)) out.dropLast(1) + last.copy(times = last.times + c.times) else out + c
    }

    internal fun digits(n: String) = n.filter { it in '0'..'9' }

    /** Names by the last 7 digits of their numbers; [same] then compares the whole numbers. */
    class Names(people: List<Person>, private val same: (String, String) -> Boolean) {
        private val by = HashMap<String, MutableList<Pair<String, String>>>()
        init { for (p in people) for ((_, n) in p.numbers) digits(n).takeIf { it.isNotEmpty() }?.let { by.getOrPut(it.takeLast(7)) { ArrayList() } += n to p.name } }
        fun of(number: String): String? = digits(number).takeIf { it.isNotEmpty() }?.let { d -> by[d.takeLast(7)]?.firstOrNull { same(it.first, number) }?.second }
    }

    /** The phone's favorites first, then the numbers called most; never an emergency number, never one without digits. */
    fun quick(people: List<Person>, calls: List<Recent>, names: Names, isEmergency: (String) -> Boolean): List<Person> {
        fun fine(n: String) = digits(n).isNotEmpty() && !isEmergency(n)
        val stars = people.filter { it.starred }.mapNotNull { p -> p.numbers.filter { fine(it.second) }.ifEmpty { null }?.let { p.copy(numbers = it) } }
        val often = calls.filter { it.kind == Recent.Kind.OUT && fine(it.number) }.groupBy { digits(it.number).takeLast(7) }.values
            .sortedByDescending { l -> l.sumOf { it.times } }.map { l -> l.first().let { Person(names.of(it.number) ?: it.number, listOf("" to it.number), false) } }
        return (stars + often.filter { o -> stars.none { s -> s.numbers.any { digits(it.second).takeLast(7) == digits(o.numbers[0].second).takeLast(7) } } }).take(QUICK)
    }

    /** [ended]: the car said it has read the phone's contacts; [error]: that it couldn't. */
    fun state(permission: Boolean, people: Int, ended: Boolean, error: Boolean, sinceMs: Long): PhoneBook.State = when {
        !permission -> PhoneBook.State.NO_PERMISSION
        people > 0 -> PhoneBook.State.READY
        ended || error || sinceMs >= WAIT_MS -> PhoneBook.State.NOT_ALLOWED_ON_PHONE
        else -> PhoneBook.State.LOADING
    }
}

/**
 * The contacts and the last calls of the phone that is connected now, from the car's own store, in memory only: not in
 * the settings, a profile, a backup, a report or a log. The car keeps an earlier phone's contacts until that phone is
 * removed; those are never asked for. [clear] when the phone goes or the page is switched off.
 */
object PhoneBook {
    enum class State { EMPTY, LOADING, READY, NOT_ALLOWED_ON_PHONE, NO_PERMISSION }
    data class Book(val people: List<Person> = emptyList(), val recents: List<Recent> = emptyList(), val quick: List<Person> = emptyList(), val state: State = State.EMPTY) {
        override fun toString() = "book($state)"
    }

    private val books = MutableStateFlow(Book())
    val book: StateFlow<Book> = books.asStateFlow()

    private val worker by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "phone-book").apply { isDaemon = true } } }
    /** Whose book it is, and since when that phone is there. Changed with every [clear], so a reading that was still under way is dropped. */
    private class Of(val phone: String, val at: Long) { @Volatile var ended = false; @Volatile var error = false }
    @Volatile private var of: Of? = null
    @Volatile private var names: BookRules.Names? = null

    val phone: String? get() = of?.phone

    fun load(context: Context, phone: String) {
        val app = context.applicationContext ?: context
        val o = of?.takeIf { it.phone == phone } ?: Of(phone, android.os.SystemClock.elapsedRealtime()).also { clear(); of = it; books.value = Book(state = State.LOADING)
            // the phone may say nothing at all
            worker.schedule({ read(app, it) }, BookRules.WAIT_MS + 500, TimeUnit.MILLISECONDS) }
        worker.execute { read(app, o) }
    }

    /** The car has read [phone]'s contacts ([contacts]) or calls, or couldn't ([error]). */
    fun arrived(context: Context, phone: String, contacts: Boolean, error: Boolean) {
        val app = context.applicationContext ?: context
        val o = of?.takeIf { it.phone.equals(phone, ignoreCase = true) } ?: return
        if (contacts) { o.ended = !error; o.error = error }
        worker.execute { read(app, o) }
        // the favorites come last, and nothing is said of them
        if (!contacts) worker.schedule({ read(app, o) }, 15, TimeUnit.SECONDS)
    }

    /** "Read again": as if the phone had just connected. */
    fun again(context: Context, phone: String) { clear(); load(context, phone) }

    fun nameOf(number: String): String? = names?.of(number)

    fun clear() { of = null; names = null; books.value = Book() }

    internal fun setForPreview(b: Book) { books.value = b; names = BookRules.Names(b.people) { x, y -> BookRules.digits(x) == BookRules.digits(y) } }

    private fun may(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun read(c: Context, o: Of) {
        if (of !== o) return
        val contacts = may(c, Manifest.permission.READ_CONTACTS)
        val people = if (contacts) runCatching { people(c, o.phone) }.getOrDefault(emptyList()) else emptyList()
        val n = BookRules.Names(people) { a, b -> PhoneNumberUtils.compare(a, b) }
        val calls = if (may(c, Manifest.permission.READ_CALL_LOG)) runCatching { recents(c, o.phone) }.getOrDefault(emptyList()) else emptyList()
        val joined = BookRules.joined(calls).map { it.copy(name = it.number.takeIf { x -> x.isNotEmpty() }?.let(n::of)) }
        val b = Book(people, joined, BookRules.quick(people, calls, n) { Calls.isEmergency(c, it) },
            BookRules.state(contacts, people.size, o.ended, o.error, android.os.SystemClock.elapsedRealtime() - o.at))
        synchronized(this) { if (of === o) { names = n; books.value = b } }
    }

    /** Both fields of the account, always: with one alone, or none, Android would answer with every phone's contacts. */
    internal fun accountQuery(phone: String): Map<String, String> {
        require(phone.isNotBlank())
        return mapOf(ContactsContract.RawContacts.ACCOUNT_NAME to phone, ContactsContract.RawContacts.ACCOUNT_TYPE to BookRules.ACCOUNT_TYPE)
    }

    private fun people(c: Context, phone: String): List<Person> {
        val p = ContactsContract.CommonDataKinds.Phone.CONTENT_URI.buildUpon().apply { for ((k, v) in accountQuery(phone)) appendQueryParameter(k, v) }.build()
        val rows = ArrayList<BookRules.Row>()
        c.contentResolver.query(p, arrayOf(ContactsContract.CommonDataKinds.Phone.CONTACT_ID, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.LABEL, ContactsContract.CommonDataKinds.Phone.STARRED), null, null, null)?.use { q ->
            while (q.moveToNext()) rows += BookRules.Row(q.getLong(0), q.getString(1).orEmpty(),
                ContactsContract.CommonDataKinds.Phone.getTypeLabel(c.resources, q.getInt(3), q.getString(4)).toString(), q.getString(2).orEmpty(), q.getInt(5) == 1)
        }
        return BookRules.people(rows)
    }

    private fun recents(c: Context, phone: String): List<Recent> {
        require(phone.isNotBlank())
        val out = ArrayList<Recent>()
        val uri: Uri = CallLog.Calls.CONTENT_URI
        c.contentResolver.query(uri, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE), CallLog.Calls.PHONE_ACCOUNT_ID + "=?", arrayOf(phone), CallLog.Calls.DATE + " DESC")?.use { q ->
            while (out.size < BookRules.RECENTS && q.moveToNext())
                out += Recent(null, BookRules.number(q.getString(0)), BookRules.kind(q.getInt(1)), if (q.isNull(2)) null else q.getLong(2).takeIf { it > 0 }, 1)
        }
        return out
    }
}
