package io.github.sugarglance.installer

import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdbParsingTest {
    @Test fun onlyWatchesCountAsWatches() {
        assertTrue(Adb.isWatch("nosdcard,watch"))
        assertTrue(Adb.isWatch("watch"))
        assertFalse(Adb.isWatch("nosdcard")) // a phone
        assertFalse(Adb.isWatch("tablet"))
        assertFalse(Adb.isWatch("")) // no answer: refuse
        assertFalse(Adb.isWatch("smartwatchish"))
    }

    @Test fun mdnsServices() {
        val out = """
            List of discovered mdns services
            adb-38271RTJWN9JQQ-bjlFwa	_adb-tls-connect._tcp	192.168.4.203:40627
            adb-38271RTJWN9JQQ-bjlFwa	_adb-tls-pairing._tcp	192.168.4.203:37123
            something	_other._tcp	1.2.3.4:5
        """.trimIndent()
        val list = Adb.parseMdns(out)
        assertEquals(2, list.size)
        assertEquals("192.168.4.203:40627", list[0].address)
        assertFalse(list[0].isPairing)
        assertTrue(list[1].isPairing)
    }

    @Test fun broadcastResultData() {
        val out = """Broadcasting: Intent { cmp=io.github.sugarglance/.SetupReceiver (has extras) }
Broadcast completed: result=0, data="{"ok":true,"setUp":true}""""
        assertEquals("""{"ok":true,"setUp":true}""", Adb.broadcastData(out))
        assertNull(Adb.broadcastData("Broadcast completed: result=0"))
    }

    @Test fun versionCodeMatchesThePackageExactly() {
        val out = "package:io.github.sugarglance.face versionCode:3\npackage:io.github.sugarglance versionCode:7\n"
        assertEquals(7, Adb.versionCode(out, "io.github.sugarglance"))
        assertEquals(3, Adb.versionCode(out, "io.github.sugarglance.face"))
        assertNull(Adb.versionCode("package:io.github.sugarglance.face versionCode:3", "io.github.sugarglance"))
    }

    @Test fun lockIsAddedWithoutDroppingOtherServices() {
        val lock = "io.github.sugarglance/io.github.sugarglance.LockService"
        assertEquals(lock, Adb.withService("null", lock))
        assertEquals(lock, Adb.withService("", lock))
        val talkback = "com.google.android.marvin.talkback/.TalkBackService"
        assertEquals("$talkback:$lock", Adb.withService(talkback, lock)) // TalkBack kept
        assertEquals("$talkback:$lock", Adb.withService("$talkback:$lock", lock)) // not doubled
    }
}

class FormTest {
    private fun good() = Form(
        source = Source.LIBRE,
        username = "parent@example.com",
        password = "pw",
        pin = "2468",
        pinAgain = "2468",
        people = listOf(PersonRow("Mom", "(555) 010-0001", "Mom, Mommy"), PersonRow(), PersonRow(), PersonRow()),
    )

    @Test fun goodFormHasNoProblemsAndBuildsSettings() {
        assertEquals(emptyList(), good().problems())
        val j = good().toSettingsJson()
        assertEquals("libre", j.getString("source"))
        assertEquals("5550100001", j.getJSONArray("people").getJSONObject(0).getString("number"))
        assertEquals(2, j.getJSONArray("people").getJSONObject(0).getJSONArray("names").length())
        assertEquals(1, j.getJSONArray("people").length()) // blank rows dropped
        val low = j.getJSONObject("rules").getJSONArray("rules").getJSONObject(0)
        assertEquals("below", low.getString("when"))
        assertEquals(70, low.getInt("value"))
        // Fields for other sources aren't sent.
        assertEquals("", j.getString("url"))
    }

    @Test fun problemsAreReadable() {
        assertTrue(good().copy(pinAgain = "1357").problems().any { "match" in it })
        assertTrue(good().copy(pin = "12", pinAgain = "12").problems().any { "4 to 8" in it })
        assertTrue(good().copy(password = "").problems().any { "password" in it })
        assertTrue(good().copy(people = List(4) { PersonRow() }).problems().any { "at least one person" in it })
        assertTrue(good().copy(people = listOf(PersonRow("Mom", "123", "Mom"))).problems().any { "phone number" in it })
        assertTrue(good().copy(people = listOf(PersonRow("Mom", "5550100001", " , "))).problems().any { "contacts" in it })
        assertTrue(good().copy(source = Source.NIGHTSCOUT, url = "http://ns.example.com").problems().any { "https" in it })
        assertTrue(good().copy(low = AlarmRow(true, "20", AlertStyle.ALARM)).problems().any { "Low alarm" in it })
    }

    @Test fun reconfiguringKeepsSecretsUnlessRetyped() {
        val fromWatch = JSONObject(
            """{"source":"libre","username":"parent@example.com","password":"(set)","pin":"(set)","token":"",
                "region":"us","patientId":"","url":"",
                "people":[{"label":"Mom","number":"5550100001","names":["Mom","Mommy"]}],
                "rules":{"snoozeMinutes":20,"rules":[
                  {"name":"Low","enabled":true,"from":"00:00","to":"23:59","when":"below","value":75,"alert":"vibrate"}]}}""",
        )
        val f = Form.fromWatch(fromWatch)
        assertTrue(f.existing)
        assertEquals("Mom, Mommy", f.people[0].names)
        assertEquals(4, f.people.size)
        assertEquals("75", f.low.value)
        assertFalse(f.high.on) // no high rule on the watch
        assertEquals("20", f.snoozeMinutes)
        assertEquals(emptyList(), f.problems()) // blank password and PIN are fine: kept
        val j = f.toSettingsJson()
        assertEquals(KEEP, j.getString("password"))
        assertEquals(KEEP, j.getString("pin"))
        // Retyping replaces.
        assertEquals("1111", f.copy(pin = "1111", pinAgain = "1111").toSettingsJson().getString("pin"))
    }
}
