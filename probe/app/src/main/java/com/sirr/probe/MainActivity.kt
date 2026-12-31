package com.sirr.probe

import android.app.Activity
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

private fun finishSetup(context: Context) {
    val dpm = context.getSystemService(DevicePolicyManager::class.java)
    if (!dpm.isProfileOwnerApp(context.packageName)) return
    val admin = ComponentName(context, Admin::class.java)
    dpm.setProfileName(admin, "تجربة")
    dpm.setProfileEnabled(admin)
}

class Admin : DeviceAdminReceiver() {
    override fun onProfileProvisioningComplete(context: Context, intent: Intent) = finishSetup(context)
}

class MainActivity : Activity() {
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dpm = getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(this, Admin::class.java)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setPadding(48, 48, 48, 48)
        }
        status = TextView(this).apply { textSize = 18f }
        layout.addView(status)

        fun button(label: String, action: () -> String) = layout.addView(Button(this).apply {
            text = label
            setOnClickListener {
                status.text = try { action() } catch (e: Exception) { "فشل: ${e.message}" }
            }
        })

        if (!dpm.isProfileOwnerApp(packageName)) {
            status.text = "النسخة الشخصية"
            button("إنشاء ملف العمل") {
                val intent = Intent(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE)
                    .putExtra(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME, admin)
                startActivityForResult(intent, 1)
                "اتبع خطوات النظام، ثم افتح نسخة التطبيق ذات الحقيبة"
            }
        } else {
            finishSetup(this)
            status.text = "داخل ملف العمل"
            val calculators = listOf("com.sec.android.app.popupcalculator", "com.google.android.calculator")

            fun setHidden(hidden: Boolean): String {
                val done = calculators.any { dpm.setApplicationHidden(admin, it, hidden) }
                return if (!done) "لم يتغير شيء: أضف الحاسبة أولاً"
                else if (hidden) "أخفيت الحاسبة، ابحث عنها في الدرج" else "أظهرت الحاسبة"
            }
            button("١. إضافة الحاسبة") {
                val added = calculators.any { runCatching { dpm.enableSystemApp(admin, it) }.isSuccess }
                if (added) "أضيفت الحاسبة" else "تعذرت إضافة الحاسبة"
            }
            button("٢. إخفاء الحاسبة") { setHidden(true) }
            button("٣. إظهار الحاسبة") { setHidden(false) }
            button("حذف ملف العمل (إنهاء التجربة)") {
                dpm.wipeData(0)
                "جارٍ الحذف"
            }
        }
        setContentView(layout)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        status.text = if (resultCode == RESULT_OK) "تم الإنشاء. افتح النسخة ذات الحقيبة"
        else "لم يُنشأ ملف العمل"
    }
}
