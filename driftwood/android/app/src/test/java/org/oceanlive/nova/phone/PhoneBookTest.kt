package org.oceanlive.nova.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.ui.PhoneText
import java.util.Date

/** Contacts and recent calls of the connected phone, from made-up rows. */
class PhoneBookTest {
    private fun row(id: Long, name: String, number: String, star: Boolean = false, label: String = "Mobile") = BookRules.Row(id, name, label, number, star)
    private fun recent(n: String, k: Recent.Kind = Recent.Kind.OUT, at: Long? = 1) = Recent(null, n, k, at, 1)
    private val people = BookRules.people(listOf(row(1, "Wren", "(555) 555-0101", true), row(1, "Wren", "555 555 0102", label = "Work"), row(1, "Wren", "5555550101"), row(2, "alder", "555-0103"), row(3, "", "555-0104"), row(4, "Nobody", " ")))
    private val names = BookRules.Names(people) { a, b -> BookRules.digits(a).takeLast(7) == BookRules.digits(b).takeLast(7) }

    /** With one field of the account alone Android answers with every phone's contacts. */
    @Test fun onlyTheConnectedPhone() {
        assertEquals(mapOf("account_name" to "02:00:00:00:00:01", "account_type" to "com.android.bluetooth.pbapsink"), PhoneBook.accountQuery("02:00:00:00:00:01"))
        assertTrue(runCatching { PhoneBook.accountQuery("") }.isFailure)
    }

    @Test fun people() {
        assertEquals(listOf("555-0104", "alder", "Wren"), people.map { it.name }); assertEquals(listOf("Mobile" to "(555) 555-0101", "Work" to "555 555 0102"), people.last().numbers); assertTrue(people.last().starred)
        assertEquals("Wren", names.of("+1 555 555 0102")); assertEquals("alder", names.of("5550103")); assertNull(names.of("")); assertNull(names.of("5550199"))
    }

    @Test fun recents() {
        val l = BookRules.joined(listOf(recent("555-0103", at = 5), recent("5550103", Recent.Kind.MISSED, 4), recent("555-0104"), recent("555-0103"), recent(""), recent("", at = null)))
        assertEquals(listOf(2, 1, 1, 1, 1), l.map { it.times }); assertEquals(5L, l[0].at); assertEquals(Recent.Kind.OUT, l[0].kind)
        assertEquals(listOf("", "", "", "555-0100"), listOf(null, " ", "-1", "555-0100").map(BookRules::number)); assertEquals(listOf(Recent.Kind.IN, Recent.Kind.OUT, Recent.Kind.MISSED, Recent.Kind.IN, Recent.Kind.DECLINED), (1..5).map(BookRules::kind))
        assertEquals("", PhoneText.line(recent("", at = null), null, Date(0))); assertTrue(PhoneText.line(l[0], "Mobile", Date(5)).startsWith("Mobile, 2 times, "))
    }

    @Test fun quickRow() {
        val calls = listOf(recent("555-0103"), recent("555-0105"), recent("555-0105"), recent("5555550101"), recent("911"), recent("911"), recent("911"), recent(""), recent("555-0106", Recent.Kind.IN), recent("555-0107"), recent("555-0108"))
        val q = BookRules.quick(people, calls, names) { it == "911" }
        assertEquals(listOf("Wren", "555-0105", "alder", "555-0107"), q.map { it.name }); assertTrue(BookRules.quick(listOf(Person("Help", listOf("" to "911"), true)), emptyList(), names) { it == "911" }.isEmpty())
    }

    @Test fun whatIsMissing() {
        fun s(permission: Boolean = true, people: Int = 0, ended: Boolean = false, error: Boolean = false, ms: Long = 0) = BookRules.state(permission, people, ended, error, ms)
        assertEquals(PhoneBook.State.LOADING, s()); assertEquals(PhoneBook.State.READY, s(people = 1)); assertEquals("the phone gave an empty list", PhoneBook.State.NOT_ALLOWED_ON_PHONE, s(ended = true)); assertEquals(PhoneBook.State.NOT_ALLOWED_ON_PHONE, s(error = true))
        assertEquals(PhoneBook.State.NOT_ALLOWED_ON_PHONE, s(ms = 60_000)); assertEquals(PhoneBook.State.LOADING, s(ms = 59_000)); assertEquals(PhoneBook.State.NO_PERMISSION, s(permission = false, people = 5))
    }
}
