package com.yourname.rental

import android.app.Activity
import android.app.ActivityManager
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
import android.view.View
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
                "Not set up yet. From a computer run:\n\nadb shell dpm set-device-owner $packageName/.AdminReceiver"
            )
            prefs.getBoolean("expired", false) -> pinScreen("Rental time is over.\nEnter owner PIN", false)
            prefs.getLong("end", 0) > 0 -> { gridScreen(); h.postDelayed(tick, 1000) }
            else -> setupScreen()
        }
    }

    private fun box(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 48, 48, 48)
        setBackgroundColor(0xEE000000.toInt())
    }

    private fun label(t: String) = TextView(this).apply { text = t; setTextColor(Color.WHITE); textSize = 18f }

    private fun message(t: String) { val v = box(); v.addView(label(t)); setContentView(v) }

    private fun setupScreen() {
        val root = box()
        val pin = EditText(this).apply {
            hint = "Owner PIN (min 4 digits)"; setHintTextColor(Color.GRAY); setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        val mins = EditText(this).apply {
            hint = "Rental minutes"; setHintTextColor(Color.GRAY); setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val code = EditText(this).apply {
            hint = "Renter lock-screen code (min 4 digits)"; setHintTextColor(Color.GRAY); setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        root.addView(label("New rental")); root.addView(pin); root.addView(code); root.addView(mins)
        root.addView(label("Allowed apps:"))
        val checks = ArrayList<CheckBox>()
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (ri in launchable()) {
            val cb = CheckBox(this).apply {
                text = ri.loadLabel(packageManager); setTextColor(Color.WHITE)
                tag = ri.activityInfo.packageName
            }
            checks.add(cb); list.addView(cb)
        }
        val scroll = ScrollView(this).apply { addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(Button(this).apply {
            text = "Start rental"
            setOnClickListener {
                val p = pin.text.toString()
                val m = mins.text.toString().toLongOrNull() ?: 0L
                val chosen = checks.filter { it.isChecked }.map { it.tag as String }
                val rc = code.text.toString()
                if (p.length < 4 || rc.length < 4 || m <= 0 || chosen.isEmpty()) {
                    Toast.makeText(context, "Enter both codes, minutes and pick apps", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val tok = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
                dpm.setPasswordQuality(admin, DevicePolicyManager.PASSWORD_QUALITY_NUMERIC)
                dpm.setPasswordMinimumLength(admin, 4)
                val ok = dpm.setResetPasswordToken(admin, tok) && dpm.resetPasswordWithToken(admin, rc, tok, 0)
                if (!ok) {
                    Toast.makeText(context, "Could not set lock code. Set the tablet screen lock to None first.", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                prefs.edit().putString("tok", Base64.encodeToString(tok, Base64.NO_WRAP)).apply()
                prefs.edit().putString("pin", p).putStringSet("apps", chosen.toSet())
                    .putLong("end", System.currentTimeMillis() + m * 60000)
                    .putBoolean("expired", false).apply()
                dpm.setLockTaskPackages(admin, (chosen + packageName).toTypedArray())
                dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_HOME or
                    DevicePolicyManager.LOCK_TASK_FEATURE_OVERVIEW or DevicePolicyManager.LOCK_TASK_FEATURE_KEYGUARD)
                val f = IntentFilter(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT)
                }
                dpm.addPersistentPreferredActivity(admin, f, ComponentName(context, MainActivity::class.java))
                startLockTask()
                render()
            }
        })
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
                setOnClickListener { packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it) } }
            }
            grid.addView(cell)
        }
        root.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(TextView(this).apply {
            text = "Owner"; setTextColor(Color.argb(120, 255, 255, 255)); gravity = Gravity.END
            setOnClickListener { pinScreen("Owner PIN", true) }
        })
        setContentView(root)
    }

    private fun pinScreen(title: String, cancelable: Boolean) {
        val root = box()
        val pin = EditText(this).apply {
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        root.addView(label(title)); root.addView(pin)
        root.addView(Button(this).apply {
            text = "Unlock"
            setOnClickListener {
                if (pin.text.toString() == prefs.getString("pin", null)) endRental()
                else Toast.makeText(context, "Wrong PIN", Toast.LENGTH_SHORT).show()
            }
        })
        if (cancelable) root.addView(Button(this).apply { text = "Cancel"; setOnClickListener { render() } })
        setContentView(root)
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
