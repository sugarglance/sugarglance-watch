package io.github.sugarglance

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private const val MIN = 60_000L
private const val NOW = 1_797_000_000_000L

private fun r(minAgo: Long, mgdl: Int, dir: String = "Flat") = Reading(NOW - minAgo * MIN, mgdl, dir)

private fun detailText(b: BgResult) = when (val d = b.detail) {
    is Detail.Fixed -> d.text
    is Detail.Since -> d.template
}

class InterpretTest {
    @Test fun freshReadingShowsNumberArrowAndDelta() {
        val b = CgmRules.interpret(listOf(r(1, 142, "SingleUp"), r(6, 138)), NOW, 500)
        assertEquals("142↑", b.big)
        assertEquals("ok", b.status)
        assertEquals("+4 · ^1 ago", detailText(b))
        assertEquals(142, b.value)
    }

    @Test fun orderAndDuplicatesDontMatter() {
        val b = CgmRules.interpret(listOf(r(6, 150), r(1, 140), r(1, 140)), NOW, 500)
        assertEquals("140→", b.big)
        assertEquals("-10 · ^1 ago", detailText(b))
    }

    @Test fun noChangeShowsPlusMinusZero() =
        assertEquals("±0 · ^1 ago", detailText(CgmRules.interpret(listOf(r(0, 120), r(5, 120)), NOW, 500)))

    @Test fun deltaOnlyFromThreeToEightMinutesBefore() {
        // 12 min gap: no delta rather than a misleading jump.
        assertEquals("^1 ago", detailText(CgmRules.interpret(listOf(r(0, 120), r(12, 90)), NOW, 500)))
        // Picks the reading closest to 5 minutes before.
        assertEquals("+5 · ^1 ago", detailText(CgmRules.interpret(listOf(r(0, 120), r(5, 115), r(8, 100)), NOW, 500)))
    }

    @Test fun staleAfterFifteenMinutes() {
        val b = CgmRules.interpret(listOf(r(16, 142)), NOW, 500)
        assertEquals("--", b.big)
        assertEquals("stale", b.status)
        assertEquals("No reading ^1", detailText(b))
        assertEquals(0, b.value) // never an old number as if current
        assertEquals("ok", CgmRules.interpret(listOf(r(14, 142)), NOW, 500).status)
    }

    @Test fun loAndHiFollowTheSensor() {
        assertEquals("LO", CgmRules.interpret(listOf(r(0, 39)), NOW, 500).big)
        assertEquals("HI", CgmRules.interpret(listOf(r(0, 401)), NOW, 400).big) // Dexcom tops out at 400
        assertEquals("401→", CgmRules.interpret(listOf(r(0, 401)), NOW, 500).big) // Libre at 500
        // No delta against LO/HI.
        assertEquals("^1 ago", detailText(CgmRules.interpret(listOf(r(0, 39), r(5, 60)), NOW, 500)))
    }

    @Test fun nothingOrJunkMeansNoCgmData() {
        assertEquals("No CGM data", detailText(CgmRules.interpret(emptyList(), NOW, 500)))
        // Readings far in the future (bad clock) or impossible values are dropped.
        val b = CgmRules.interpret(listOf(Reading(NOW + 60 * MIN, 120), r(0, 0), r(0, 2000)), NOW, 500)
        assertEquals("--", b.big)
    }

    @Test fun directionSpellings() {
        assertEquals("Flat", CgmRules.direction("flat"))
        assertEquals("NOT COMPUTABLE", CgmRules.direction("NOT_COMPUTABLE"))
        assertEquals("DoubleDown", CgmRules.direction(7))
        assertEquals("NONE", CgmRules.direction("sideways"))
    }
}

class NightscoutTest {
    @Test fun parsesEntries() {
        val list = NightscoutSource.parse(
            """[{"type":"sgv","sgv":142,"date":$NOW,"direction":"FortyFiveUp"},
               {"sgv":138,"mills":${NOW - 5 * MIN},"trend":4},
               {"type":"mbg","mbg":150,"date":$NOW},
               {"type":"sgv","date":$NOW}]""",
        )
        assertEquals(listOf(Reading(NOW, 142, "FortyFiveUp"), Reading(NOW - 5 * MIN, 138, "Flat")), list)
    }

    @Test fun notAListIsAServerError() {
        try {
            NightscoutSource.parse("""{"status":401}""")
            fail()
        } catch (e: CgmException) {
            assertEquals(CgmFailure.SERVER, e.failure)
        }
    }
}

class DexcomTest {
    @Test fun parsesReadingsAndSkipsSensorStates() {
        val list = DexcomShareSource.parse(
            """[{"WT":"Date($NOW)","Value":142,"Trend":"Flat"},
               {"WT":"/Date(${NOW - 5 * MIN}-0500)/","Value":138,"Trend":3},
               {"WT":"Date(${NOW - 10 * MIN})","Value":5,"Trend":"NotComputable"},
               {"WT":"garbage","Value":120,"Trend":"Flat"}]""",
        )
        assertEquals(listOf(Reading(NOW, 142, "Flat"), Reading(NOW - 5 * MIN, 138, "FortyFiveUp")), list)
    }

    @Test fun dates() {
        assertEquals(NOW, DexcomShareSource.parseDate("Date($NOW)"))
        assertEquals(1_765_000_000_000L, DexcomShareSource.parseDate("2025-12-06T05:46:40Z"))
        assertNull(DexcomShareSource.parseDate("2025-12-06 05:46:40")) // no zone: refuse, never guess
    }

    @Test fun loginErrors() {
        assertEquals(CgmFailure.LOGIN, DexcomShareSource.loginError(HttpReply(500, """{"Code":"AccountPasswordInvalid"}""")).failure)
        assertEquals(CgmFailure.ACCOUNT, DexcomShareSource.loginError(HttpReply(500, """{"Code":"SSO_AuthenticateMaxAttemptsExceeed"}""")).failure)
        assertEquals(CgmFailure.BLOCKED, DexcomShareSource.loginError(HttpReply(429, "")).failure)
        assertEquals(CgmFailure.SERVER, DexcomShareSource.loginError(HttpReply(503, "down")).failure)
    }
}

class LibreTest {
    @Test fun timestampsAreUtc() {
        val ms = LibreLinkUpSource.parseTimestamp("12/8/2026 3:04:05 PM")!!
        assertEquals(java.time.Instant.parse("2026-12-08T15:04:05Z").toEpochMilli(), ms)
        assertEquals(java.time.Instant.parse("2026-12-08T00:04:05Z").toEpochMilli(), LibreLinkUpSource.parseTimestamp("12/8/2026 12:04:05 AM"))
        assertEquals(java.time.Instant.parse("2026-12-08T12:04:05Z").toEpochMilli(), LibreLinkUpSource.parseTimestamp("12/8/2026 12:04:05 PM"))
        assertNull(LibreLinkUpSource.parseTimestamp("2/31/2026 1:00:00 PM")) // no silent date shift
        assertNull(LibreLinkUpSource.parseTimestamp(""))
    }

    @Test fun graphPutsLiveReadingFirstWithItsTrend() {
        val graph = JSONObject(
            """{"connection":{"glucoseMeasurement":{"FactoryTimestamp":"12/8/2026 3:04:05 PM","ValueInMgPerDl":142,"TrendArrow":4}},
                "graphData":[{"FactoryTimestamp":"12/8/2026 2:59:05 PM","ValueInMgPerDl":137.6},
                             {"FactoryTimestamp":"bad","ValueInMgPerDl":120}]}""",
        )
        val list = LibreLinkUpSource.parseGraph(graph)
        assertEquals(2, list.size)
        assertEquals(142, list[0].mgdl)
        assertEquals("FortyFiveUp", list[0].direction)
        assertEquals(138, list[1].mgdl) // rounded
        assertEquals("NONE", list[1].direction) // history carries no trend
    }

    @Test fun transportFailuresAreNamed() {
        fun failure(code: Int, body: String) = try {
            LibreLinkUpSource.read(HttpReply(code, body), "login")
            null
        } catch (e: CgmException) {
            e.failure
        }
        assertEquals(CgmFailure.BLOCKED, failure(403, "<html><title>Access denied</title></html>"))
        assertEquals(CgmFailure.BLOCKED, failure(403, """{"status":920,"data":{"minimumVersion":"4.17.0"}}"""))
        assertEquals(CgmFailure.BLOCKED, failure(429, ""))
        assertEquals(CgmFailure.LOGIN, failure(401, "{}"))
        assertEquals(CgmFailure.ACCOUNT, failure(200, """{"status":0,"data":{"message":"Account locked"}}"""))
        assertNull(failure(200, """{"status":0,"data":{}}"""))
    }

    @Test fun regions() {
        assertEquals("https://api.libreview.io", LibreLinkUpSource.regionBase(""))
        assertEquals("https://api-eu.libreview.io", LibreLinkUpSource.regionBase("EU"))
        try {
            LibreLinkUpSource.regionBase("eu.evil.com/")
            fail()
        } catch (e: CgmException) {
            assertEquals(CgmFailure.SERVER, e.failure)
        }
    }
}

class SettingsTest {
    private fun valid() = JSONObject(
        """{"source":"libre","username":"parent@example.com","password":"pw","pin":"1234",
            "people":[{"label":"Mom","number":"(555) 010-0001","names":["Mom","Mommy"]}],
            "rules":{"snoozeMinutes":15,"rules":[]}}""",
    )

    @Test fun validSettingsParseAndNormalize() {
        val s = WatchSettings.fromJson(valid())
        assertEquals(SourceKind.LIBRE, s.source)
        assertEquals("5550100001", s.people[0].number) // digits only
        assertEquals(setOf("Mom", "Mommy"), s.people[0].names)
        assertTrue(s.isSetUp)
        // Round trip.
        assertEquals(s, WatchSettings.fromJson(s.toJson()))
    }

    @Test fun maskedJsonHidesSecrets() {
        val m = WatchSettings.fromJson(valid()).toMaskedJson()
        assertEquals("(set)", m.getString("password"))
        assertEquals("(set)", m.getString("pin"))
        assertFalse(m.toString().contains("\"pw\""))
    }

    @Test fun rejectsWithAReason() {
        fun reason(change: JSONObject.() -> Unit): String? = try {
            WatchSettings.fromJson(valid().apply(change))
            null
        } catch (e: IllegalArgumentException) {
            e.message
        }
        assertTrue(reason { put("source", "fitbit") }!!.contains("source"))
        assertTrue(reason { put("pin", "12") }!!.contains("pin"))
        assertTrue(reason { put("password", "") }!!.contains("password"))
        assertTrue(reason { put("source", "nightscout"); put("url", "http://insecure") }!!.contains("https"))
        assertTrue(reason { getJSONArray("people").getJSONObject(0).put("names", org.json.JSONArray()) }!!.contains("contact name"))
        assertTrue(reason { put("source", "dexcom"); put("region", "mars") }!!.contains("region"))
        assertNull(reason { put("source", "nightscout"); put("url", "https://ns.example.com/") }) // token optional
    }

    @Test fun notSetUpWithoutSourceOrPin() {
        assertFalse(WatchSettings().isSetUp)
        assertFalse(WatchSettings(source = SourceKind.NIGHTSCOUT, pin = "").isSetUp)
    }
}
