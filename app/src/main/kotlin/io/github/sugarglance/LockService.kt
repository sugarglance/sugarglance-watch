package io.github.sugarglance

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

private const val SYSUI = "com.google.android.wearable.sysui"

/** Element IDs of the watch face picker ("wfp2_managementui_root", ...), editor and face list. */
private val FACE_MANAGEMENT_IDS = listOf("managementui", "wfp2", "editor", "complication_picker")

/** Screen dims at 15 s; go back to the face a little before. */
private const val IDLE_RETURN_MS = 12_000L

/** Events that mean someone is using the watch (not clocks ticking). */
private val USER_ACTIVITY = setOf(
    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
    AccessibilityEvent.TYPE_VIEW_CLICKED,
    AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
    AccessibilityEvent.TYPE_VIEW_SCROLLED,
    AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
)

/** Never sent to the face for being idle: calls, SOS, the keyboard. */
private val IDLE_EXEMPT = setOf(
    "com.google.android.dialer",
    "com.android.server.telecom",
    "com.android.phone",
    "com.qti.confuridialer",
    "com.google.android.apps.safetyhub",
    "com.google.android.inputmethod.latin",
)

/** The title of a notification: for a text, who it's from. */
private val CARD_TITLE_IDS = setOf("trayview_card_title", "full_view_default_title_text")

/**
 * A text's sender may be seen: exactly one of TEXT_SENDERS_ALLOWED, or one
 * followed by a count or extra ("Grandma (2)", "Grandma • 3 messages").
 */
private fun isAllowedSender(title: String) = personForName(title) != null

/** Messages' conversation screen (history + reply buttons). */
private const val CONVERSATION_SCREEN = "MessagesActivity"

/** Messages' hand-off screens on the way to the quick reply screen (Text button). */
private val SEND_SCREENS = listOf("SendToProxyActivity", "SendMessageActivity")

/** A message in a Messages conversation reads "<sender> said <text>." */
private val SAID = Regex("""^(.+?) said """)

/**
 * The app name shown on a notification ("Photos", "Messages", ...): on cards in
 * the swipe-up list, and on the full-screen view (pop-up, or a card opened).
 */
private val CARD_APP_NAME_IDS = setOf("trayview_card_app_name", "full_view_default_app_name")

/** Shared between the service and the PIN screen (same process). */
object LockState {
    @Volatile private var unlockedUntil = 0L

    /** Also true while the watch isn't set up: no PIN yet, so the lock stays out of the way. */
    fun isUnlocked() = !Settings.current.isSetUp || SystemClock.elapsedRealtime() < unlockedUntil

    fun unlock() {
        unlockedUntil = SystemClock.elapsedRealtime() + UNLOCK_MINUTES * 60_000
    }

    fun lock() {
        unlockedUntil = 0L
    }

    /**
     * Test hook (adb only, TestReceiver): for 60 s, [name] counts as a
     * stranger, so the "close texts from strangers" check can be tried with a
     * text from Dad.
     */
    @Volatile private var testStranger: String? = null
    @Volatile private var testStrangerUntil = 0L

    fun treatAsStrangerForTest(name: String) {
        testStranger = name
        testStrangerUntil = SystemClock.elapsedRealtime() + 60_000
    }

    fun isTestStranger(name: String) =
        name == testStranger && SystemClock.elapsedRealtime() < testStrangerUntil
}

/**
 * Parental lock. Watches which app comes to the front; anything outside
 * ALWAYS_ALLOWED is covered by the PIN screen until the PIN is entered.
 *
 * It's an accessibility service because that is the only way an ordinary app
 * can see which app is in front. It reads the package name of each new window,
 * and, in the system UI only, element IDs, to spot the watch face picker.
 * Locked, the picker is closed straight away so BG Face always stays on, and
 * so is any notification (list or pop-up) showing a card from an app other
 * than texts and calls: no Photos pictures, no Google cards. Turned on with adb (see README); Settings is
 * itself locked, so it can't be turned off from the watch.
 */
class LockService : AccessibilityService() {

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            LockState.lock()
            // When the screen dims, his BG face must be what shows: not an app
            // blurred under a system clock, and never a PIN pad. Nothing else
            // is opening now, so this can't race. A call carries on in the
            // background if the call screen is sent home.
            //   face                -> leave it
            //   app list (sysui)    -> Back, which returns to the face (Home would open the app list)
            //   any other app       -> Home, which returns to the face
            if (AlarmActivity.current != null) return // a ringing alarm keeps the screen
            val pkg = lastWindowPackage ?: rootInActiveWindow?.packageName?.toString() ?: return
            val launcher = pkg == SYSUI &&
                (lastWindowClass?.contains("Launcher") == true || showsAppList(rootInActiveWindow))
            when {
                launcher -> {
                    Log.i(TAG, "lock: screen off over the app list, back to the face")
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
                pkg == SYSUI -> Unit
                else -> {
                    Log.i(TAG, "lock: screen off over $pkg, back to the face")
                    performGlobalAction(GLOBAL_ACTION_HOME)
                }
            }
        }
    }

    // Back to the face BEFORE the screen dims (15 s): the dimmed screen keeps a
    // blurred picture of whatever was showing, so acting at screen-off (above)
    // is too late for that picture. Taps, scrolls and screen changes restart it.
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val idleReturn = Runnable { returnToFaceIfIdle() }

    private fun returnToFaceIfIdle() {
        if (LockState.isUnlocked() || AlarmActivity.current != null) return
        val pkg = lastWindowPackage ?: return
        val cls = lastWindowClass.orEmpty()
        when {
            pkg == SYSUI && (cls.contains("Launcher") || showsAppList(rootInActiveWindow)) -> {
                Log.i(TAG, "lock: idle on the app list, back to the face")
                performGlobalAction(GLOBAL_ACTION_BACK)
            }
            pkg == SYSUI -> Unit // face, tiles, notifications, reply screen
            pkg in IDLE_EXEMPT -> Unit // a call, SOS, typing
            pkg == MESSAGES_PACKAGE && inApprovedConversation -> Unit // reading, or recording a voice message
            else -> {
                Log.i(TAG, "lock: idle in $pkg, back to the face")
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
        }
    }

    /** The app list ("appsList"), whatever window class it reported. */
    private fun showsAppList(root: AccessibilityNodeInfo?): Boolean {
        if (root == null || root.packageName?.toString() != SYSUI) return false
        return root.findAccessibilityNodeInfosByViewId("$SYSUI:id/appsList").isNotEmpty()
    }

    // A call comes in, is missed, or is returned: redraw the face's ring.
    private val callLogChanged = object : android.database.ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = BgComplicationService.requestUpdateAll(this@LockService)
    }

    override fun onServiceConnected() {
        instance = this
        Log.i(TAG, "lock: service on")
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        try {
            contentResolver.registerContentObserver(android.provider.CallLog.Calls.CONTENT_URI, true, callLogChanged)
        } catch (e: SecurityException) {
            Log.w(TAG, "lock: no call log permission, missed calls won't light the face")
        }
    }

    private var lastFaceCheck = 0L

    /** Package of the last window that came to the front (for the screen-off rule). */
    @Volatile private var lastWindowPackage: String? = null
    @Volatile private var lastWindowClass: String? = null

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return

        if (event.eventType in USER_ACTIVITY) {
            handler.removeCallbacks(idleReturn)
            handler.postDelayed(idleReturn, IDLE_RETURN_MS)
        }

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            // Ignore the keyboard and system overlays: they sit on top of the app.
            if (pkg != "com.google.android.inputmethod.latin" && pkg != "com.google.android.apps.wearable.systemui") {
                lastWindowPackage = pkg
                lastWindowClass = event.className?.toString()
                // Left the approved conversation (another app, or another Messages screen).
                val cls = lastWindowClass.orEmpty()
                if (pkg != MESSAGES_PACKAGE || (cls.endsWith("Activity") && !cls.endsWith(CONVERSATION_SCREEN))) {
                    inApprovedConversation = false
                }
            }
        }

        // The face, its picker and its editor are all the same system app, so
        // the package can't tell them apart. Look for the picker/editor by
        // element ID and back out of it: the face itself stays on screen.
        if (pkg == SYSUI) {
            val now = SystemClock.elapsedRealtime()
            // Emoji / voice / keyboard on a text pop-up: he's replying, so it's read.
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED &&
                event.source?.viewIdResourceName?.contains(":id/full_view_ime_") == true
            ) {
                textViewSender?.let { Missed.clearText(this, it) }
            }
            if (now - lastFaceCheck < 250) return
            lastFaceCheck = now
            val screen = scanSysUi(rootInActiveWindow)
            if (screen.tray) lastTraySeen = now
            if (screen.textView == null) {
                // No text on screen: the next one gets checked afresh.
                textViewOk = false
                textViewScrolls = 0
                textViewSender = null
            }
            if (LockState.isUnlocked()) {
                // Parent unlocked: no closing, but a text popping up still counts as unread for him.
                screen.textView?.labels?.firstNotNullOfOrNull { personForName(it) }?.let { textShown(it, now) }
                return
            }
            if (screen.faceManagement) {
                Log.i(TAG, "lock: closing watch face picker/editor")
                performGlobalAction(GLOBAL_ACTION_BACK)
            } else if (screen.blockedCardApp != null) {
                // A notification from his phone that isn't a text (Photos
                // memories, Google, Omnipod...), in the swipe-up list or as a
                // pop-up. Close the screen with Back. Never dismiss it: a
                // dismissal on the watch syncs back and clears it on his phone.
                Log.i(TAG, "lock: closing notification from ${screen.blockedCardApp}")
                performGlobalAction(GLOBAL_ACTION_BACK)
            } else if (screen.textView != null) {
                checkTextView(screen.textView)
            }
            return
        }

        if (pkg == MESSAGES_PACKAGE) {
            checkMessages()
            return
        }

        if (LockState.isUnlocked()) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (pkg in ALWAYS_ALLOWED) return

        // Cover it with the PIN pad. (Not "go home first, then show the pad":
        // the home transition lands after the pad opens and closes it.)
        Log.i(TAG, "lock: blocked $pkg")
        startActivity(
            Intent(this, PinActivity::class.java).putExtra(PinActivity.EXTRA_PACKAGE, pkg).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION,
            ),
        )
    }

    /**
     * The conversation on screen was checked and is with PEOPLE only. What
     * opens inside it ("Choose an option", the voice recorder, emoji) doesn't
     * look like a conversation, but belongs to it: allowed until he leaves.
     */
    @Volatile private var inApprovedConversation = false

    private var lastMessagesCheck = 0L
    private var lastConversationTap = 0L
    private var conversationScrolls = 0

    /**
     * Messages. Opening a conversation for the Text button or the lit face
     * (Conversation.pending): on the conversation list, tap that person's
     * conversation. In an approved conversation, its people's texts count as
     * read. Locked:
     * only a conversation in which everyone who wrote is him ("You") or one of
     * TEXT_SENDERS_ALLOWED stays; the list, new conversations and any other
     * thread go home. The quick reply screen passes through SEND_SCREENS:
     * let those by.
     */
    // While looking for a conversation: look again shortly even if nothing on
    // screen changes (a scroll that ends doesn't always send an event).
    private val recheckMessages = Runnable {
        lastMessagesCheck = 0
        if (lastWindowPackage == MESSAGES_PACKAGE || rootInActiveWindow?.packageName == MESSAGES_PACKAGE) checkMessages()
    }

    private fun checkMessages() {
        // lastWindowClass: content events after the window change carry no class.
        if (lastWindowPackage == MESSAGES_PACKAGE && SEND_SCREENS.any { lastWindowClass?.endsWith(it) == true }) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastMessagesCheck < 250) return
        lastMessagesCheck = now
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != MESSAGES_PACKAGE) return // already gone

        var conversation = false
        var stranger: String? = null
        val inConversation = mutableSetOf<Person>()
        val listItems = mutableListOf<AccessibilityNodeInfo>()
        var scrollable: AccessibilityNodeInfo? = null
        val stack = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var visited = 0
        while (stack.isNotEmpty() && visited < 600) {
            val node = stack.removeLast()
            visited++
            if (node.viewIdResourceName?.endsWith(":id/conversation_fragment_list") == true) conversation = true
            if (scrollable == null && node.isScrollable) scrollable = node
            val desc = node.contentDescription?.toString()
            val said = desc?.let { SAID.find(it)?.groupValues?.get(1)?.trim() }
            if (said != null && said != "You") {
                val person = personForName(said)
                if (person == null) stranger = said else inConversation += person
            }
            if (desc != null && (desc.startsWith("to ") || desc.startsWith("from "))) listItems += node
            for (i in 0 until node.childCount) node.getChild(i)?.let(stack::add)
        }

        val pending = Conversation.pending()
        if (conversation) {
            if (pending != null) {
                Conversation.done()
                inConversation += pending // he may be the only one who's written in it
            }
            if (stranger == null) inConversation.forEach { Missed.clearText(this, it) } // he's reading it
            inApprovedConversation = stranger == null
            if (stranger == null || LockState.isUnlocked()) return
            Log.i(TAG, "lock: closing Messages (conversation with $stranger)")
            performGlobalAction(GLOBAL_ACTION_HOME)
            return
        }

        // Voice recorder, "Choose an option" (reports an internal name like "gkd"),
        // emoji... inside an approved conversation. Leaving for another Messages
        // screen (the list) resets inApprovedConversation, see onAccessibilityEvent.
        if (inApprovedConversation) return

        if (pending != null) {
            openConversation(pending, listItems, scrollable, now)
            handler.removeCallbacks(recheckMessages)
            if (Conversation.pending() != null) handler.postDelayed(recheckMessages, 600)
            return
        }
        if (LockState.isUnlocked()) return
        Log.i(TAG, "lock: closing Messages (not a conversation: $lastWindowClass)")
        performGlobalAction(GLOBAL_ACTION_HOME)
    }

    /** On the conversation list: tap [person]'s conversation, scrolling to find it; none -> quick reply. */
    private fun openConversation(
        person: Person,
        items: List<AccessibilityNodeInfo>,
        scrollable: AccessibilityNodeInfo?,
        now: Long,
    ) {
        if (now - lastConversationTap < 1_500) return // a tap is already opening it
        if (items.isEmpty()) return // list still loading
        // "to Mom. . See you soon ." / "from Grandma. . Hello !."
        val item = items.firstOrNull { node ->
            val desc = node.contentDescription.toString()
            person.names.any { desc.startsWith("to $it.") || desc.startsWith("from $it.") }
        }
        if (item != null) {
            var target: AccessibilityNodeInfo? = item
            while (target != null && !target.isClickable) target = target.parent
            Log.i(TAG, "conversation: opening ${person.label}")
            (target ?: item).performAction(AccessibilityNodeInfo.ACTION_CLICK)
            lastConversationTap = now
            conversationScrolls = 0
            return
        }
        // Not on screen: scroll on, until the list won't scroll any further.
        if (scrollable != null && conversationScrolls < 6 &&
            scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        ) {
            conversationScrolls++
            return
        }
        conversationScrolls = 0
        Conversation.done()
        Conversation.reply(this, person)
    }

    /** When the swipe-up list was last on screen: a text opened from it is being read, not arriving. */
    private var lastTraySeen = 0L

    /** Sender of the text shown full screen now, for "replied from the pop-up". */
    @Volatile private var textViewSender: Person? = null

    /** A text from [person] is on screen full view: a pop-up (unread) unless opened from the list. */
    private fun textShown(person: Person, now: Long) {
        textViewSender = person
        if (now - lastTraySeen > 3_000) Missed.markText(this, person) else Missed.clearText(this, person)
    }

    /** A text shown full screen whose sender was checked and is one of PEOPLE. */
    private var textViewOk = false
    private var textViewScrolls = 0

    private val recheckSysUi = Runnable {
        lastFaceCheck = 0
        val root = rootInActiveWindow ?: return@Runnable
        if (root.packageName?.toString() != SYSUI || LockState.isUnlocked()) return@Runnable
        scanSysUi(root).textView?.let(::checkTextView)
    }

    /**
     * A text shown full screen (a pop-up, conversation style: bubbles over
     * emoji / voice / keyboard). Its sender's name is at the top. Often it's
     * readable here even scrolled out of view; if not, scroll up one step at a
     * time, only while the list says it can go further (scrolling past the top
     * closes the view). One of PEOPLE: scroll back down and leave it. Anyone
     * else, or no name found at the top: close it with Back. Never dismissed.
     */
    private fun checkTextView(view: TextView) {
        if (textViewOk) return
        val match = view.labels.firstOrNull { personForName(it) != null }
        if (match != null) {
            textViewOk = true
            val sender = personForName(match)!!
            Log.i(TAG, "lock: text from ${sender.label} (\"$match\"), allowed")
            textShown(sender, SystemClock.elapsedRealtime())
            repeat(textViewScrolls) { view.scroller?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) }
            textViewScrolls = 0
            return
        }
        val canGoUp = view.scroller?.actionList?.any {
            it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD.id
        } == true
        if (canGoUp && textViewScrolls < 12 &&
            view.scroller!!.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        ) {
            textViewScrolls++
            handler.removeCallbacks(recheckSysUi)
            handler.postDelayed(recheckSysUi, 300)
            return
        }
        Log.i(TAG, "lock: closing text, sender not approved (scrolled $textViewScrolls, saw ${view.labels.take(5)})")
        textViewScrolls = 0
        performGlobalAction(GLOBAL_ACTION_BACK)
    }

    /** A conversation-style full view: its scrolling list, and every label on it but the message bubbles. */
    private class TextView(val scroller: AccessibilityNodeInfo?, val labels: List<String>)

    private class SysUiScreen(
        val faceManagement: Boolean,
        val blockedCardApp: String?,
        /** A text shown full screen, conversation style (no app name on it). */
        val textView: TextView? = null,
        /** The swipe-up list is showing. */
        val tray: Boolean = false,
    )

    /**
     * Looks through the system UI for (a) the face picker / editor / "add new"
     * screens, by element ID, and (b) notification cards that may not be seen:
     * from an app not in NOTIFICATION_APPS_ALLOWED, or a Messages card whose
     * title (the sender) isn't one of TEXT_SENDERS_ALLOWED. Walks in screen
     * order, so each card's app name comes just before its title.
     */
    private fun scanSysUi(root: AccessibilityNodeInfo?): SysUiScreen {
        if (root == null) return SysUiScreen(false, null)
        var blocked: String? = null
        var cardApp: String? = null
        var messageBubbles = false
        var tray = false
        var sawAppName = false
        val labels = mutableListOf<String>()
        var scroller: AccessibilityNodeInfo? = null
        val stack = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var visited = 0
        while (stack.isNotEmpty() && visited < 400) {
            val node = stack.removeLast()
            visited++
            val id = node.viewIdResourceName?.substringAfter(":id/") ?: ""
            if (FACE_MANAGEMENT_IDS.any { id.contains(it, ignoreCase = true) }) return SysUiScreen(true, null)
            if (blocked == null && id in CARD_APP_NAME_IDS) {
                val app = node.text?.toString()?.trim().orEmpty()
                cardApp = app
                sawAppName = true
                if (app !in NOTIFICATION_APPS_ALLOWED) blocked = app.ifEmpty { "unknown app" }
            }
            if (id in CARD_TITLE_IDS && cardApp == "Messages") {
                val sender = node.text?.toString()?.trim().orEmpty()
                if (blocked == null && !isAllowedSender(sender)) blocked = "Messages from $sender"
            }
            if (id.startsWith("trayview_")) tray = true
            if (id == "full_view_recycler") scroller = node
            // Conversation-style text view: every label that isn't a message
            // bubble (the sender's name is one).
            if (id == "full_view_message_text") {
                messageBubbles = true
            } else {
                node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(labels::add)
                node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(labels::add)
            }
            // Children in reverse, so they come off the stack in screen order.
            for (i in node.childCount - 1 downTo 0) node.getChild(i)?.let(stack::add)
        }
        val textView = if (messageBubbles && !sawAppName) TextView(scroller, labels) else null
        return SysUiScreen(false, blocked, textView, tray)
    }

    /** TestReceiver: re-check what's on screen now, as if something changed. */
    fun recheckNow(fresh: Boolean = false) {
        if (fresh) {
            textViewOk = false
            textViewScrolls = 0
        }
        handler.post(recheckSysUi)
    }

    companion object {
        @Volatile var instance: LockService? = null
            private set
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(recheckSysUi)
        handler.removeCallbacks(idleReturn)
        handler.removeCallbacks(recheckMessages)
        runCatching { contentResolver.unregisterContentObserver(callLogChanged) }
        runCatching { unregisterReceiver(screenOff) }
        if (instance === this) instance = null
        super.onDestroy()
    }
}
