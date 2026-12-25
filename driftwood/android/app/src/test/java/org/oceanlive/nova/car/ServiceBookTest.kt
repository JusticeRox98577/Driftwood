package org.oceanlive.nova.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.ServiceBook.Job
import org.oceanlive.nova.car.ServiceBook.Plan
import org.oceanlive.nova.cluster.Units

/** The service reminders: counted from the last time, by distance, by months, or both (car/ServiceBook.kt). */
class ServiceBookTest {
    private val day = 86_400_000L
    private val from = java.util.GregorianCalendar(2026, 0, 15, 12, 0).timeInMillis
    private val mi = Units.KM_PER_MI
    private val plan = Plan(5_000 * mi, 6, 20_000 * mi, from, true)
    private fun words(p: Plan, miles: Double?, now: Long = from, units: Units = Units.MI) = ServiceBook.words(p, miles?.let { it * mi }, now, units)

    @Test fun noIntervalOfItsOwn() {
        assertNull(words(Plan(), 20_000.0)); assertFalse(ServiceBook.left(Plan(), 1e6, from).due)
        assertNull(ServiceBook.due(Job.entries.associateWith { Plan(fromKm = 0.0, fromAt = 0L) }, 1e6, from))
        for (j in Job.entries) assertFalse("no numbers in a job's name: ${j.title}", j.title.any { it.isDigit() })
    }

    @Test fun dueByDistanceOrByDate() {
        assertEquals("In 5,000 mi or 6 months", words(plan, 20_000.0))
        assertEquals("In 1,200 mi or 6 months", words(plan, 23_800.0)); assertEquals("In 340 mi or 6 months", words(plan, 24_663.0))
        assertEquals("In 3,000 mi or 3 weeks", words(plan, 22_000.0, from + 160 * day)); assertEquals("In 3,000 mi or 1 day", words(plan, 22_000.0, from + 180 * day))
        assertEquals("Due now", words(plan, 25_000.0)); assertEquals("Due now", words(plan, 22_000.0, from + 181 * day))
        assertEquals("In 6 months", words(plan.copy(everyKm = null), 30_000.0)); assertEquals("In 10 mi", words(plan.copy(everyMonths = null), 24_999.0))
        assertEquals("In 8,000 km or 6 months", words(plan, 20_000.0, units = Units.KM))
        assertEquals(Job.TIRES, ServiceBook.due(mapOf(Job.WIPERS to plan, Job.TIRES to plan), 25_000 * mi, from)); assertNull(ServiceBook.due(mapOf(Job.TIRES to plan), 21_000 * mi, from))
    }

    @Test fun whatCantBeCountedIsntGuessed() {
        assertEquals("the odometer isn't read", "In 6 months", words(plan, null))
        assertEquals("Every 5,000 mi, once the odometer is read", words(plan.copy(everyMonths = null), null))
        assertEquals("lower than it was", "In 6 months", words(plan, 19_000.0))
        assertEquals("a clock set back", "In 5,000 mi", words(plan, 20_000.0, from - 40 * day)); assertFalse(ServiceBook.left(plan, null, 0L).due)
        // counted from the first time it is read
        val p = Plan(everyKm = 5_000 * mi, fromAt = from)
        assertEquals(20_000 * mi, ServiceBook.filled(p, 20_000 * mi).fromKm!!, .01); assertSame(plan, ServiceBook.filled(plan, 1.0)); assertSame(p, ServiceBook.filled(p, null))
    }

    @Test fun choosingAndDone() {
        // up from nothing, down to nothing, in the driver's own round numbers
        var km: Double? = null
        repeat(5) { km = ServiceBook.stepKm(km, true, Units.MI) }; assertEquals("5,000 mi", ServiceBook.every(km!!, Units.MI)); assertEquals("8,000 km", ServiceBook.every(km!!, Units.KM))
        assertEquals("9,000 km", ServiceBook.every(ServiceBook.stepKm(km, true, Units.KM)!!, Units.KM)); assertEquals("7,000 km", ServiceBook.every(ServiceBook.stepKm(km, false, Units.KM)!!, Units.KM))
        repeat(5) { km = ServiceBook.stepKm(km, false, Units.MI) }; assertNull(km); assertNull(ServiceBook.stepKm(null, false, Units.MI))
        assertEquals(100_000, Units.MI.distance(ServiceBook.stepKm(100_000 * mi, true, Units.MI)!!).toInt())
        assertEquals(3, ServiceBook.stepMonths(null, true)); assertEquals(6, ServiceBook.stepMonths(3, true)); assertNull(ServiceBook.stepMonths(3, false)); assertEquals(60, ServiceBook.stepMonths(60, true)); assertNull(ServiceBook.stepMonths(null, false))
        // the first choice counts from today; a later one keeps the last time
        val first = ServiceBook.change(Plan(), 5_000 * mi, null, 21_000 * mi, from)
        assertEquals(21_000 * mi, first.fromKm!!, .01); assertEquals(from, first.fromAt); assertFalse(first.done)
        // switched off, and a year later on again: from that day
        val off = ServiceBook.change(first, null, null, 22_000 * mi, from + day); assertFalse(off.set)
        assertEquals("In 5,000 mi", words(ServiceBook.change(off, 5_000 * mi, null, 40_000 * mi, from + 400 * day), 40_000.0, from + 400 * day))
        val done = ServiceBook.done(first, 26_000 * mi, from + 90 * day)
        assertTrue(done.done); assertEquals("In 5,000 mi", words(done, 26_000.0, from + 90 * day))
        assertEquals(done.fromKm, ServiceBook.change(done, 10_000 * mi, 12, 27_000 * mi, from + 99 * day).fromKm)
    }

    @Test fun theFile() {
        val all = mapOf(Job.TIRES to plan, Job.WIPERS to Plan(everyMonths = 12, fromAt = from), Job.COOLANT to Plan())
        assertEquals(all, ServiceBook.decode(ServiceBook.encode(all)))
        for (bad in listOf(null, "", "[]", "{", "{\"GONE\":{}}")) assertTrue(ServiceBook.decode(bad).isEmpty())
        assertEquals(Plan(), ServiceBook.decode("""{"TIRES":{"everyKm":-3,"everyMonths":900,"fromKm":"x"}}""")[Job.TIRES])
        val dir = java.nio.file.Files.createTempDirectory("service").toFile()
        try {
            ServiceBook.set(dir, Job.TIRES, plan)
            val f = java.io.File(dir, "service.json"); var n = 0; while (!f.exists() && n++ < 200) Thread.sleep(10)
            assertEquals(plan, ServiceBook.decode(f.readText())[Job.TIRES])
        } finally { ServiceBook.setForPreview(emptyMap()); dir.deleteRecursively() }
    }
}
