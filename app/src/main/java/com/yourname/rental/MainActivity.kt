package com.yourname.rental

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.widget.*

class MainActivity : Activity() {
    private lateinit var dpm: DevicePolicyManager
    private lateinit var admin: ComponentName
    private lateinit var prefs: SharedPreferences
    private val h = Handler(Looper.getMainLooper())

    private val tick = object : Runnable {
        override fun run() {
            val end = prefs.getLong("end", 0)
            if (end > 0 && System.currentTimeMillis() >= end) expire() else h.postDelayed(this, 1000)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        dpm = getSystemService(DevicePolicyManager::class.java)
        admin = ComponentName(this, AdminReceiver::class.java)
        prefs = getSharedPreferences("rental", MODE_PRIVATE)
    }

    override fun onResume() {
        super.onResume()
        val am = getSystemService(ActivityManager::class.java)
        if (dpm.isDeviceOwnerApp(packageName) && prefs.getLong("end", 0) > 0 &&
            am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_NONE &&
            dpm.isLockTaskPermitted(packageName)
        ) startLockTask()
        render()
    }

    private fun render() {
        h.removeCallbacks(tick)
        when {
            !dpm.isDeviceOwnerApp(packageName) -> message(
                "Not set up yet. Run:\n\nadb shell dpm set-device-owner $packageName/.AdminReceiver"
            )
            prefs.getBoolean("expired", false) -> pinScreen("Rental time is over.\nEnter owner PIN", false) { endRental() }
            prefs.getLong("end", 0) > 0 -> { gridScreen(); h.postDelayed(tick, 1000) }
            prefs.getString("pin", null) == null -> setupScreen(true)
            else -> idleScreen()
        }
    }

    // ---------- UI helpers ----------
    private fun box() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 48, 48, 48)
        setBackgroundColor(0xEE000000.toInt())
    }

    private fun label(t: String) = TextView(this).apply { text = t; setTextColor(Color.WHITE); textSize = 18f }

    private fun field(hint: String, secret: Boolean = false) = EditText(this).apply {
        this.hint = hint
        setHintTextColor(Color.DKGRAY); setTextColor(Color.BLACK)
        inputType = InputType.TYPE_CLASS_NUMBER or
            (if (secret) InputType.TYPE_NUMBER_VARIATION_PASSWORD else 0)
    }

    private fun button(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; setOnClickListener { onClick() }
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun message(t: String) { val v = box(); v.addView(label(t)); setContentView(v) }

    // ---------- Screens ----------
    /** One-time setup, also used by the owner to edit apps and codes later. */
    private fun setupScreen(first: Boolean) {
        val root = box()
        val pin = field(if (first) "Owner PIN (min 4 digits)" else "New owner PIN (blank = keep)", true)
        val code = field(if (first) "Renter lock-screen code (min 4 digits)" else "New renter code (blank = keep)")
        root.addView(label(if (first) "First-time setup" else "Owner settings"))
        root.addView(pin); root.addView(code)
        root.addView(label("Allowed apps:"))
        val current = prefs.getStringSet("apps", emptySet())!!
        val checks = ArrayList<CheckBox>()
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (ri in launchable()) {
            val pkg = ri.activityInfo.packageName
            val cb = CheckBox(this).apply {
                text = ri.loadLabel(packageManager); setTextColor(Color.WHITE)
                tag = pkg; isChecked = current.contains(pkg)
            }
            checks.add(cb); list.addView(cb)
        }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(button("Save") {
            val p = pin.text.toString(); val c = code.text.toString()
            val chosen = checks.filter { it.isChecked }.map { it.tag as String }.toSet()
            if ((first && (p.length < 4 || c.length < 4)) ||
                (p.isNotEmpty() && p.length < 4) || (c.isNotEmpty() && c.length < 4) || chosen.isEmpty()
            ) { toast("Codes need 4+ digits and pick at least one app"); return@button }
            val e = prefs.edit().putStringSet("apps", chosen)
            if (p.isNotEmpty()) e.putString("pin", p)
            if (c.isNotEmpty()) e.putString("rcode", c)
            e.apply(); render()
        })
        if (!first) root.addView(button("Cancel") { render() })
        setContentView(root)
    }

    /** Normal screen between rentals: just enter the time. */
    private fun idleScreen() {
        val root = box()
        val mins = field("Rental minutes")
        root.addView(label("Ready for a rental")); root.addView(mins)
        root.addView(button("Start rental") {
            val m = mins.text.toString().toLongOrNull() ?: 0L
            if (m <= 0) toast("Enter the minutes") else startRental(m)
        })
        root.addView(button("Owner settings") { pinScreen("Owner PIN", true) { setupScreen(false) } })
        setContentView(root)
    }

    private fun gridScreen() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 64, 32, 32) }
        val grid = GridLayout(this).apply { columnCount = 5 }
        val allowed = prefs.getStringSet("apps", emptySet())!!
        for (ri in launchable().filter { allowed.contains(it.activityInfo.packageName) }) {
            val pkg = ri.activityInfo.packageName
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(24, 24, 24, 24)
                addView(ImageView(context).apply {
                    setImageDrawable(ri.loadIcon(packageManager))
                    layoutParams = LinearLayout.LayoutParams(144, 144)
                })
                addView(TextView(context).apply {
                    text = ri.loadLabel(packageManager); setTextColor(Color.WHITE)
                    textSize = 12f; gravity = Gravity.CENTER
                    setShadowLayer(4f, 0f, 0f, Color.BLACK)
                })
                setOnClickListener { launchApp(pkg) }
            }
            grid.addView(cell)
        }
        root.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(TextView(this).apply {
            text = "Owner"; setTextColor(Color.argb(120, 255, 255, 255)); gravity = Gravity.END
            setPadding(32, 32, 32, 32)
            setOnClickListener { pinScreen("Owner PIN (ends the rental)", true) { endRental() } }
        })
        setContentView(root)
    }

    private fun pinScreen(title: String, cancelable: Boolean, onOk: () -> Unit) {
        val root = box()
        val pin = field("PIN", true)
        root.addView(label(title)); root.addView(pin)
        root.addView(button("Unlock") {
            if (pin.text.toString() == prefs.getString("pin", null)) onOk() else toast("Wrong PIN")
        })
        if (cancelable) root.addView(button("Cancel") { render() })
        setContentView(root)
    }

    // ---------- Rental logic ----------
    private fun launchApp(pkg: String) {
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: return
        val o = ActivityOptions.makeBasic().apply { setLockTaskEnabled(true) }
        try { startActivity(i, o.toBundle()) } catch (e: Exception) { toast("Could not open: ${e.message}") }
    }

    private fun startRental(mins: Long) {
        val rc = prefs.getString("rcode", null) ?: return
        val allowed = prefs.getStringSet("apps", emptySet())!!
        val tok = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        dpm.setPasswordQuality(admin, DevicePolicyManager.PASSWORD_QUALITY_NUMERIC)
        dpm.setPasswordMinimumLength(admin, 4)
        val ok = dpm.setResetPasswordToken(admin, tok) && dpm.resetPasswordWithToken(admin, rc, tok, 0)
        if (!ok) { toast("Could not set lock code. Set the tablet screen lock to None first."); return }
        prefs.edit().putString("tok", Base64.encodeToString(tok, Base64.NO_WRAP))
            .putLong("end", System.currentTimeMillis() + mins * 60000)
            .putBoolean("expired", false).apply()
        dpm.setLockTaskPackages(admin, (allowed + packageName).toTypedArray())
        dpm.setLockTaskFeatures(
            admin, DevicePolicyManager.LOCK_TASK_FEATURE_HOME or
                DevicePolicyManager.LOCK_TASK_FEATURE_OVERVIEW or DevicePolicyManager.LOCK_TASK_FEATURE_KEYGUARD
        )
        val f = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT)
        }
        dpm.addPersistentPreferredActivity(admin, f, ComponentName(this, MainActivity::class.java))
        startLockTask()
        render()
    }

    private fun expire() {
        prefs.edit().putBoolean("expired", true).apply()
        // Removing the other apps from the allow-list kicks them out of the foreground
        dpm.setLockTaskPackages(admin, arrayOf(packageName))
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        render()
    }

    private fun endRental() {
        h.removeCallbacks(tick)
        prefs.edit().remove("end").putBoolean("expired", false).apply()
        try { stopLockTask() } catch (e: Exception) {}
        prefs.getString("tok", null)?.let {
            dpm.resetPasswordWithToken(admin, null, Base64.decode(it, Base64.NO_WRAP), 0)
            prefs.edit().remove("tok").apply()
        }
        dpm.clearPackagePersistentPreferredActivities(admin, packageName)
        dpm.setLockTaskPackages(admin, arrayOf())
        render()
    }

    private fun launchable() = packageManager
        .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .filter { it.activityInfo.packageName != packageName }
        .sortedBy { it.loadLabel(packageManager).toString().lowercase() }
}
