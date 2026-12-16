package io.github.sugarglance

// A family's details (data source and login, people, PIN, alarm rules) are
// not in the code: the desktop installer sends them to the watch, where
// Settings keeps them encrypted. See Settings.kt and SetupReceiver.kt.

/**
 * The people behind the Call and Text buttons, and the only ones whose texts
 * and conversations he can see while locked. [names] are his contacts' names
 * for that number, as Messages shows them ("Grandma said ..."): rename a
 * contact on his phone -> update it here.
 */
data class Person(val label: String, val number: String, val names: Set<String>)

/** Up to four, from the installer: label on the button, phone number, names in the child's contacts. */
val PEOPLE: List<Person> get() = Settings.current.people

val TEXT_SENDERS_ALLOWED: Set<String> get() = PEOPLE.flatMap { it.names }.toSet()

/** The person with this phone number (last 10 digits compared), if any. */
fun personForNumber(number: String?): Person? {
    val digits = number?.filter(Char::isDigit)?.takeLast(10) ?: return null
    return PEOPLE.firstOrNull { it.number.takeLast(10) == digits }
}

/** The person Messages calls [name] ("Grandma", "Grandma (2)"...), if any. */
fun personForName(name: String?): Person? {
    val n = name?.trim() ?: return null
    if (LockState.isTestStranger(n)) return null
    return PEOPLE.firstOrNull { p -> p.names.any { n == it || n.startsWith("$it ") } }
}

fun personForLabel(label: String?): Person? = PEOPLE.firstOrNull { it.label == label }

/** Google Messages: texts from his phone show up here. */
const val MESSAGES_PACKAGE = "com.google.android.apps.messaging"

/** Every fetch is logged under this tag: adb logcat -s BgComplication */
const val TAG = "SugarGlance"

// ---------------------------------------------------------------------------
// App lock (LockService). Anything not listed below needs the PIN.
// ---------------------------------------------------------------------------

/** The parent's PIN, from the installer. Empty until the watch is set up (the lock stays off). */
val PIN: String get() = Settings.current.pin

/** After the right PIN, everything stays open this long (or until the screen turns off). */
const val UNLOCK_MINUTES = 5L

/**
 * Never locked. Getting this wrong locks him out of something he needs, so
 * when in doubt a package belongs here.
 */
/**
 * While locked, notification cards from these apps (by the name shown on the
 * card) may be seen, in pop-ups and in the swipe-up list. If the list holds any
 * other card (Photos, Google, Omnipod...), the whole list is closed: the
 * parent unlocks first (long-press the number, PIN) to see it.
 */
val NOTIFICATION_APPS_ALLOWED = setOf("Messages", "Phone", "SugarGlance")

val ALWAYS_ALLOWED = setOf(
    // This app: BG screen, call buttons, alarm, the PIN pad itself; and the face.
    "io.github.sugarglance",
    "io.github.sugarglance.face",
    // Home: watch face, tiles, notifications, app list, power menu.
    "android",
    "com.google.android.wearable.sysui",
    "com.google.android.apps.wearable.systemui",
    "com.google.wear.watchface.runtime",
    "com.google.android.wearable.watchface.rwf",
    // Calls, in and out.
    "com.google.android.dialer",
    "com.android.server.telecom",
    "com.android.phone",
    "com.qti.confuridialer",
    // Emergency SOS.
    "com.google.android.apps.safetyhub",
    // Messages is not here: LockService allows only conversations with the
    // people in PEOPLE (see TEXT_SENDERS_ALLOWED).
    // Keyboard and permission prompts that appear over allowed apps.
    "com.google.android.inputmethod.latin",
    "com.google.android.permissioncontroller",
)
