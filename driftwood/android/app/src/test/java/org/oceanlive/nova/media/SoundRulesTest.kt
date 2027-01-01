package org.oceanlive.nova.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.FiskerLauncher
import org.oceanlive.nova.media.SoundRules.Area
import org.oceanlive.nova.media.SoundRules.Place
import org.oceanlive.nova.media.SoundRules.Preset
import org.oceanlive.nova.media.SoundRules.Settings
import org.oceanlive.nova.media.SoundRules.Tone
import org.oceanlive.nova.media.SoundRules.Tones

/** The equalizer's sliders and presets, the point in the car's drawing, and what of it goes out. */
class SoundRulesTest {
    @Test fun threeTonesOrFive() {
        assertEquals(listOf("Bass", "Mid", "Treble"), SoundRules.sliders(false).map { it.label })
        assertEquals(listOf("Deep bass", "Bass", "Mid", "Treble", "High treble"), SoundRules.sliders(true).map { it.label })
        assertEquals("the outer two are no bands of the equalizer", listOf(null, 0, 1, 2, null), Tone.entries.map { it.band })
        for (t in Tone.entries) { assertEquals(6, Tones().with(t, 6).level(t)); assertEquals(1, Tone.entries.count { Tones().with(t, 6).level(it) == 6 }) }
        assertEquals("without the outer two nothing is said of them", Tones(null, 2, 0, 0, null), Tones(5, 2, 0, 0, 5).on(false)); assertEquals(Tones(5, 2, 0, 0, 5), Tones(5, 2, 0, 0, 5).on(true))
    }

    /** The outer two are there when the amplifier reads both, whatever size the car says it has. */
    @Test fun whenTheAmplifierHasFive() {
        assertEquals(listOf(true, true, false, false, null, null, null), listOf("2", " 2\n", "1", "0", "", "3", null).map { SoundRules.biggest(it) })
        for (big in listOf(true, false, null)) {
            for ((low, high) in listOf(10 to 10, 0 to 20, 16 to 0)) assertTrue("$low $high $big", SoundRules.five(low, high, big))
            for ((low, high) in listOf(null to null, 10 to null, null to 10, -1 to -1)) assertEquals("$low $high $big: the biggest has them all, as on Fisker's own page", big == true, SoundRules.five(low, high, big))
            // both 0 may be readings nobody filled, and 255 is no level: they only count on a car that says it has the biggest one
            for ((low, high) in listOf(0 to 0, 255 to 255, 31 to 10)) assertEquals("$low $high $big", big == true, SoundRules.five(low, high, big))
        }
    }

    /** An outer tone the driver never set: no number, nothing that goes out, and no preset is lit that would say it is at 0. */
    @Test fun notSetYet() {
        val new = Settings(); assertEquals(listOf(null, 0, 0, 0, null), Tone.entries.map { new.tones.level(it) }); assertEquals("–", SoundRules.shown(null))
        assertEquals(emptyList<Tone>(), SoundRules.outer(emptyMap(), new.tones)); assertEquals(listOf(Tone.SUB), SoundRules.outer(emptyMap(), new.tones.with(Tone.SUB, 0)))
        assertNull(SoundRules.chosen(new, true)); assertEquals(SoundRules.UNSET_LINE, SoundRules.line(new, true)); assertEquals(SoundRules.UNSET_LINE, SoundRules.line(new.copy(tones = new.tones.with(Tone.SUB, 2)), true))
        assertEquals("As the music was made", SoundRules.line(new, false))
        // Reset, a preset and Mine set them all; heard flat, only those that are set
        assertEquals(Tones(0, 0, 0, 0, 0), new.reset(true).tones); assertEquals(new.tones, new.reset(false).tones)
        assertEquals(Tones(4, 6, 0, 0, 0), SoundRules.choose(new, Preset.BASS.ordinal, true).tones); assertEquals(Tones(null, 6, 0, 0, null), SoundRules.choose(new, Preset.BASS.ordinal, false).tones)
        val old = SoundRules.decode("4,0,0,ALL,")!!; val mine = SoundRules.choose(old, Preset.entries.size, true); assertEquals(Tones(0, 4, 0, 0, 0), mine.tones); assertEquals("still lit", Preset.entries.size, SoundRules.chosen(mine, true))
        assertEquals(Tones(null, 0, 0, 0, 0), Tones(null, 4, 2, 1, 5).flat()); assertEquals(Tones(0, 4, 0, 0, null), Tones(null, 4).filled(listOf(Tone.SUB)))
        assertEquals("only the place was moved: nothing of the driver's own yet", null, SoundRules.keep(new, new.copy(place = Place(3, 3)), true).mine)
    }

    @Test fun aFingerOnASlider() {
        for (l in SoundRules.LEVELS) assertEquals("$l", l, SoundRules.levelAt(SoundRules.wayDown(l)))
        assertEquals(10, SoundRules.levelAt(-3f)); assertEquals(10, SoundRules.levelAt(0f)); assertEquals(-10, SoundRules.levelAt(1f)); assertEquals(-10, SoundRules.levelAt(4f)); assertEquals(.5f, SoundRules.wayDown(0), 0f)
        // from the top to the bottom every level comes once, none is jumped over, and 0 is the widest by far
        val all = (0..10_000).map { SoundRules.levelAt(it / 10_000f) }
        assertEquals(SoundRules.LEVELS.toList().reversed(), all.fold(listOf<Int>()) { l, x -> if (l.lastOrNull() == x) l else l + x })
        val wide = all.groupingBy { it }.eachCount(); assertTrue("$wide", SoundRules.LEVELS.all { it == 0 || wide.getValue(0) > 3 * wide.getValue(it) })
        assertEquals("+4", SoundRules.shown(4)); assertEquals("−6", SoundRules.shown(-6)); assertEquals("0", SoundRules.shown(0))
    }

    @Test fun aFingerInTheCar() {
        // the driver's seat is in front on the left, or on the right
        assertEquals(Area.DRIVER.place, SoundRules.placeAt(0f, 0f, rhd = false)); assertEquals(Area.PASSENGER.place, SoundRules.placeAt(0f, 0f, rhd = true))
        assertEquals(Area.DRIVER.place, SoundRules.placeAt(1f, 0f, rhd = true)); assertEquals(Area.ALL.place, SoundRules.placeAt(.52f, .47f, rhd = false)); assertEquals(Area.BACK.place, SoundRules.placeAt(.5f, 1f, rhd = true))
        for (r in listOf(true, false)) for (side in SoundRules.LEVELS) for (front in SoundRules.LEVELS) Place(side, front).let { assertEquals(it, SoundRules.placeAt(SoundRules.across(it, r), SoundRules.down(it), r)) }
        assertEquals(Area.entries.toList(), Area.entries.map { Area.of(it.place) }); assertNull(Area.of(Place(3, 3))); assertEquals(Area.PASSENGER, Area.nearest(Place(8, 7))); assertEquals(Area.ALL, Area.nearest(Place(3, 2)))
        assertEquals("Driver", SoundRules.words(Area.DRIVER.place)); assertEquals("To the back, to the passenger's side", SoundRules.words(Place(3, -2))); assertEquals("To the driver's side", SoundRules.words(Place(-3, 0)))
    }

    /** Left is -10 and front 10; the driver's side by the wheel. Nothing beyond what the car takes, whatever it is asked. */
    @Test fun whatGoesOut() {
        for ((a, left) in listOf(Area.DRIVER to true, Area.PASSENGER to false)) { assertEquals(if (left) -10 else 10, SoundRules.balance(a.place, rhd = false)); assertEquals(if (left) 10 else -10, SoundRules.balance(a.place, rhd = true)) }
        for (a in listOf(Area.ALL, Area.FRONT, Area.BACK)) for (r in listOf(true, false)) assertEquals(0, SoundRules.balance(a.place, r))
        assertEquals(listOf(0, 10, 10, 10, -10), Area.entries.map { it.place.front })
        for (l in listOf(-99, -10, 0, 10, 99)) for (r in listOf(true, false)) for (s in SoundRules.plan(null, Settings(Tones(l, l, l, l, l), Place(l, l)), r)) assertTrue("$s", when (s) {
            is SoundRules.Level -> s.band in 0..2 && s.level in -10..10; is SoundRules.Balance -> s.value in -10..10; is SoundRules.Fade -> s.value in -10..10 })
        // the car's own word only makes it smaller, and a nonsense one counts for nothing
        assertEquals(listOf(5, 10, 10, 10, 10), listOf(-5..5, -100..100, 0..0, 3..9, null).map { SoundRules.within(10, it) })
        assertEquals(listOf(SoundRules.Level(0, 4), SoundRules.Balance(-3)), SoundRules.plan(Settings(), Settings(Tones(bass = 4, sub = 9), Place(-3, 0)), rhd = false))
        assertEquals(emptyList<SoundRules.Send>(), SoundRules.plan(Settings(), Settings(surround = true), rhd = false))
        assertEquals(listOf(Tone.HIGH), SoundRules.outer(mapOf(Tone.SUB to 4, Tone.HIGH to 1), Tones(sub = 4, high = 0))); assertEquals(listOf(Tone.SUB, Tone.HIGH), SoundRules.outer(emptyMap(), Tones(0, 0, 0, 0, 0)))
    }

    @Test fun presets() {
        for (five in listOf(true, false)) {
            assertEquals("each is another sound", Preset.entries.size, Preset.entries.map { it.tones.on(five) }.toSet().size)
            for (p in Preset.entries) { assertTrue(Tone.entries.all { p.tones.level(it)!! in SoundRules.LEVELS }); assertEquals(p, Preset.of(SoundRules.choose(Settings(), p.ordinal, five).tones, five)) }
        }
        assertTrue(Preset.NIGHT.tones.let { it.bass < 0 && it.sub!! < 0 } && Preset.BASS.tones.bass > 0 && Preset.VOICES.tones.mid > 0 && Preset.BRIGHT.tones.treble > 0)
        // a preset leaves where it plays, surround and what the driver set by hand
        val s = Settings(Tones(bass = 3), Area.BACK.place, true, Tones(bass = 3))
        assertEquals(s.copy(tones = Preset.BRIGHT.tones), SoundRules.choose(s, Preset.BRIGHT.ordinal, true))
    }

    /** "Mine" comes with the first slider moved by hand, stays over every preset and a Reset, and brings that sound back. */
    @Test fun mine() {
        val new = Settings(Preset.FLAT.tones); val own = Tones(0, 3, 0, 0, 0); assertFalse(SoundRules.MINE in SoundRules.choices(new)); assertEquals(0, SoundRules.chosen(new, true))
        val moving = new.copy(tones = own); assertNull("none, while the finger is still there", SoundRules.chosen(moving, true)); assertEquals(SoundRules.MINE_LINE, SoundRules.line(moving, true))
        var s = SoundRules.keep(new, moving, true); assertEquals(own, s.mine); assertEquals(SoundRules.MINE, SoundRules.choices(s)[SoundRules.chosen(s, true)!!])
        s = SoundRules.keep(s, SoundRules.choose(s, Preset.VOICES.ordinal, true), true); assertEquals(Preset.VOICES.ordinal, SoundRules.chosen(s, true)); assertEquals(own, s.mine)
        s = SoundRules.keep(s, s.reset(true), true); assertEquals(Preset.FLAT.tones, s.tones); assertEquals(own, s.mine)
        s = SoundRules.keep(s, SoundRules.choose(s, SoundRules.choices(s).lastIndex, true), true); assertEquals(own, s.tones)
        // dragged to where a preset stands: that preset, and the driver's own stays what it was
        s = SoundRules.keep(s, s.copy(tones = Preset.NIGHT.tones), true); assertEquals(Preset.NIGHT.ordinal, SoundRules.chosen(s, true)); assertEquals(own, s.mine)
    }

    /** Four times a second at most while a finger drags. */
    @Test fun howLongTheNextOneWaits() {
        assertEquals(listOf(0L, 250L, 100L, 0L, 0L), listOf(null, 1_000L, 850L, 750L, 5L).map { SoundRules.wait(it, 1_000L) })
        assertEquals("a clock that went back", 250L, SoundRules.wait(9_000L, 1_000L))
    }

    @Test fun kept() {
        for (s in listOf(Settings(), Settings(Tones(-10, 4, 10, 1, -3), Place(-7, 10), true, Tones(1, 2, 3, 4, 5)), Settings(surround = false), Settings(Tones(bass = 2), Area.BACK.place), Settings(Tones(3, 2, 1, 0, null), mine = Tones(null, 2, 1, 0, null)))) assertEquals(s, SoundRules.decode(SoundRules.encode(s)))
        for (bad in listOf(null, "", "1,2,3", "11,0,0,ALL,", "0,0,0,ROOF,", "a,0,0,ALL,", "0,0,0,ALL,,11,0,0,0", "0,0,0,ALL,,0,0,0,0,1,2,3,4,99", ",0,0,ALL,", "0,0,0,ALL,,0,0,0,0,1,,3,4,5")) assertNull("$bad", SoundRules.decode(bad))
    }

    /** What was set with minus and plus before is taken over as the driver's own; and an earlier Driftwood still reads what is kept now. */
    @Test fun keptByAnEarlierVersion() {
        assertEquals(Settings(Tones(bass = 4, mid = -2, treble = 6), Area.DRIVER.place, true, Tones(bass = 4, mid = -2, treble = 6)), SoundRules.decode("4,-2,6,DRIVER,true"))
        assertEquals(Settings(), SoundRules.decode("0,0,0,ALL,")); assertEquals(Settings(surround = false), SoundRules.decode("0,0,0,ALL,false"))
        assertEquals("4,-2,6,PASSENGER,true", SoundRules.encode(Settings(Tones(1, 4, -2, 6, 9), Place(9, 8), true)).split(',').take(5).joinToString(","))
        assertEquals("", SoundRules.encode(Settings()).split(',')[4])
    }

    @Test fun whyNot() {
        assertNull(SoundRules.why(FiskerLauncher.State.REMOVED, false)); assertNull(SoundRules.why(FiskerLauncher.State.UNKNOWN, false))
        assertEquals(SoundRules.LAUNCHER, SoundRules.why(FiskerLauncher.State.INSTALLED, false)); assertNotNull(SoundRules.why(null, false)); assertTrue("Demo" in SoundRules.why(FiskerLauncher.State.REMOVED, true)!!)
    }

    /** Whether the amplifier shows anything of a change: only what changed counts, only where it read a number before and after, and one that moved is enough. */
    @Test fun whatTheAmplifierShowsOfIt() {
        fun heard(bass: Int? = 0, sub: Int? = null, side: Int? = null) = SoundRules.Heard(listOf(Tone.BASS to bass, Tone.SUB to sub).mapNotNull { (t, v) -> v?.let { t to it } }.toMap(), side, null)
        val was = Settings(); val louder = Settings(Tones(bass = 4)); val here = louder.copy(place = Area.DRIVER.place)
        assertTrue(SoundRules.unmoved(was, louder, heard(0), heard(0))); assertFalse(SoundRules.unmoved(was, louder, heard(0), heard(4)))
        assertFalse("not read: nobody knows", SoundRules.unmoved(was, louder, heard(null), heard(0)) || SoundRules.unmoved(was, louder, heard(0), heard(null)))
        assertFalse("nothing changed", SoundRules.unmoved(louder, louder, heard(0), heard(0))); assertFalse("the bass doesn't count for the place", SoundRules.unmoved(louder, here, heard(0), heard(0)))
        assertFalse("one of the two moved", SoundRules.unmoved(was, here, heard(0, side = 0), heard(0, side = -10))); assertTrue(SoundRules.unmoved(was, here, heard(0, side = 0), heard(0, side = 0)))
        assertTrue(SoundRules.unmoved(was, was.copy(tones = Tones(sub = 3)), heard(sub = 10), heard(sub = 10)))
        for (want in listOf(true, false)) { assertNull(SoundRules.surroundKept(want, want)); assertEquals("The car kept surround ${if (want) "off" else "on"}", SoundRules.surroundKept(want, !want)); assertTrue("doesn't say" in SoundRules.surroundKept(want, null)!!) }
    }

    /** Fisker's own settings name it so on the biggest of the three sound systems, and only there. */
    @Test fun elsStudioIsNamedWhereTheCarHasIt() {
        assertTrue("ELS STUDIO 3D" in SoundRules.surroundLine(SoundRules.biggest("2") == true))
        for (size in listOf("0", "1", "", null)) assertTrue("$size", "ELS" !in SoundRules.surroundLine(SoundRules.biggest(size) == true))
    }
}
