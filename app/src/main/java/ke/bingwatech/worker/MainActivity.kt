package ke.bingwatech.worker

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * [WORKER-APP 2026-12-06] on-device USSD runner. Orders come from Supabase, are queued in
 * SQLite on the phone, and are fulfilled by dialling the USSD code even when the phone has
 * no internet. Results are pushed back to Supabase the next time there is a connection.
 */
class MainActivity : Activity() {

    private lateinit var emailBox: EditText
    private lateinit var passBox: EditText
    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var store: Store
    private val ui = Handler(Looper.getMainLooper())
    private var token: String? = null
    private var running = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        token = getSharedPreferences("worker", MODE_PRIVATE).getString("token", null)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(36, 48, 36, 36)
        root.setBackgroundColor(Color.parseColor("#0b0f19"))

        val title = TextView(this)
        title.text = "BingwaTech USSD worker"
        title.setTextColor(Color.WHITE)
        title.textSize = 22f
        root.addView(title)

        status = TextView(this)
        status.setTextColor(Color.parseColor("#22d3ee"))
        status.textSize = 14f
        status.setPadding(0, 12, 0, 18)
        status.text = if (token == null) "Not signed in" else "Signed in"
        root.addView(status)

        emailBox = EditText(this)
        emailBox.hint = "agent email"
        emailBox.inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        root.addView(emailBox)

        passBox = EditText(this)
        passBox.hint = "password"
        passBox.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        root.addView(passBox)

        root.addView(button("Sign in") { doLogin() })
        root.addView(button("Sync orders from Supabase") { doSync() })
        root.addView(button("Run pending queue") { doRun() })
        root.addView(button("Push results") { doPush() })
        root.addView(button("Enable USSD reader") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })

        log = TextView(this)
        log.setTextColor(Color.parseColor("#c9d6e8"))
        log.textSize = 13f
        log.setPadding(0, 18, 0, 18)

        val scroller = ScrollView(this)
        scroller.addView(log, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(scroller, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)

        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.RECEIVE_SMS), 7)
        }
        refreshCounts()
    }

    private fun button(label: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.gravity = Gravity.CENTER
        b.setOnClickListener { onClick() }
        return b
    }

    private fun say(line: String) {
        ui.post {
            log.text = (line + "\n" + log.text).take(4000)
        }
    }

    private fun refreshCounts() {
        ui.post { status.text = store.counts() }
    }

    private fun doLogin() {
        val mail = emailBox.text.toString().trim()
        val pw = passBox.text.toString()
        if (mail.isBlank() || pw.isBlank()) { say("Enter email and password"); return }
        say("Signing in…")
        Thread {
            val t = Api.login(mail, pw)
            if (t == null) { say("Sign in failed, check the details or the connection"); return@Thread }
            token = t
            getSharedPreferences("worker", MODE_PRIVATE).edit().putString("token", t).apply()
            val me = Api.call(t, JSONObject().put("action", "me"))
            val name = me?.optJSONObject("agent")?.optString("display_name") ?: "agent"
            say("Signed in as $name")
            ui.post { status.text = store.counts() }
        }.start()
    }

    private fun doSync() {
        val t = token ?: run { say("Sign in first"); return }
        say("Fetching orders…")
        Thread {
            val res = Api.call(t, JSONObject().put("action", "worker_orders"))
            if (res == null) { say("Could not reach Supabase, staying on the local queue"); return@Thread }
            val arr = res.optJSONArray("orders") ?: JSONArray()
            var added = 0
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val ref = o.optString("public_ref")
                if (ref.isBlank()) continue
                store.upsert(
                    ref,
                    o.optString("bundle"),
                    o.optString("customer_phone"),
                    o.optString("ussd_template"),
                    o.optInt("amount_kes"),
                    "pending"
                )
                added++
            }
            say("Synced $added orders")
            refreshCounts()
        }.start()
    }

    private fun doRun() {
        if (running) { say("Already running"); return }
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            say("Grant the phone permission first")
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), 7)
            return
        }
        if (UssdService.instance == null) {
            say("Enable the USSD reader in Accessibility settings, then come back")
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        val queue = store.pending()
        if (queue.isEmpty()) { say("Nothing pending"); return }
        running = true
        say("Running ${queue.size} order(s)…")
        Thread {
            for (row in queue) {
                if (row.ussd.isBlank()) {
                    store.mark(row.ref, "failed", "no ussd template on the bundle")
                    say("${row.ref}: no USSD template")
                    continue
                }
                val code = row.ussd.replace("{msisdn}", row.msisdn).replace("{amount}", row.amount.toString())
                val reply = dialAndWait(code)
                val ok = reply != null && (
                    reply.contains("success", true) ||
                        reply.contains("sent", true) ||
                        reply.contains("bundle", true) ||
                        reply.contains("confirmed", true)
                    )
                val note = (reply ?: "no reply captured").replace("\n", " ").take(180)
                store.mark(row.ref, if (ok) "delivered" else "failed", note)
                say("${row.ref}: " + (if (ok) "delivered" else "failed") + " · $note")
                Thread.sleep(2500)
            }
            running = false
            refreshCounts()
        }.start()
    }

    private fun dialAndWait(code: String): String? {
        val latch = CountDownLatch(1)
        val holder = arrayOfNulls<String>(1)
        UssdService.lastText = ""
        UssdService.listener = { text ->
            holder[0] = text
            latch.countDown()
        }
        return try {
            val uri = Uri.parse("tel:" + Uri.encode(code))
            startActivity(Intent(Intent.ACTION_CALL, uri))
            val got = latch.await(35, TimeUnit.SECONDS)
            if (got) holder[0] else null
        } catch (e: Exception) {
            null
        } finally {
            UssdService.listener = null
        }
    }

    private fun doPush() {
        val t = token ?: run { say("Sign in first"); return }
        val done = store.done()
        if (done.isEmpty()) { say("Nothing to push"); return }
        say("Pushing ${done.size} result(s)…")
        Thread {
            val results = JSONArray()
            for ((ref, note) in done) {
                results.put(JSONObject().put("ref", ref).put("note", note))
            }
            val payload = JSONObject().put("action", "worker_result").put("results", results)
            val res = Api.call(t, payload)
            if (res == null) { say("Push failed, will retry later"); return@Thread }
            for ((ref, _) in done) store.mark(ref, "delivered", "pushed")
            say("Pushed ${done.size} result(s)")
            refreshCounts()
        }.start()
    }
}
