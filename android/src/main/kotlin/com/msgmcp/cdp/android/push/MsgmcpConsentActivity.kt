package com.msgmcp.cdp.android.push

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.msgmcp.cdp.android.R
import com.msgmcp.cdp.push.PushConsentKind
import com.msgmcp.cdp.push.PushConsentResult
import com.msgmcp.cdp.push.PushConsentWording

// UNVERIFIED: this file compiles (-PwithAndroid=true) but has not run on a device.

/**
 * The SDK consent screen: the app push advertising toggle and the night (21:00-08:00) toggle,
 * under the fixed wording "광고성 정보 수신 동의 (앱 푸시)" (or the app's wording when it contains
 * 광고). Saving records the change with the wording hash and screen id, then shows the
 * processing-result notice "<sender> / <date> / 앱 푸시 광고 수신 동의(거부) / 처리 완료".
 *
 * Opened from the 수신거부 action it needs no login, starts with advertising switched off, and
 * records that denial as the unsubscribe action (DENY only).
 */
class MsgmcpConsentActivity : Activity() {
    private lateinit var adSwitch: Switch
    private lateinit var nightSwitch: Switch

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val push = MsgmcpPushAndroid.push
        if (push == null) {
            finish()
            return
        }
        val fromAction = intent.getBooleanExtra(EXTRA_FROM_UNSUBSCRIBE_ACTION, false)
        val wording = PushConsentWording.resolve(push.pushConfig.consentWording)
        val current = push.consent
        title = wording.effective

        adSwitch = Switch(this).apply {
            setText(R.string.msgmcp_consent_ad_switch)
            isChecked = !fromAction && current[PushConsentKind.PUSH_AD] == true
        }
        nightSwitch = Switch(this).apply {
            setText(R.string.msgmcp_consent_night_switch)
            isChecked = current[PushConsentKind.PUSH_NIGHT] == true
            isEnabled = adSwitch.isChecked
        }
        adSwitch.setOnCheckedChangeListener { _, checked -> nightSwitch.isEnabled = checked }

        val save = Button(this).apply {
            setText(R.string.msgmcp_consent_save)
            setOnClickListener { save(fromAction) }
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(24)
            setPadding(pad, pad, pad, pad)
            addView(text(wording.effective, 20f))
            addView(text(getString(R.string.msgmcp_consent_revoke_note), 14f))
            listOf(adSwitch, nightSwitch, save).forEach { addView(it, rowParams()) }
        }
        setContentView(ScrollView(this).apply { addView(column) })
    }

    private fun save(fromAction: Boolean) {
        val push = MsgmcpPushAndroid.push ?: return finish()
        val before = push.consent
        val ad = adSwitch.isChecked
        // Night consent has no meaning without advertising consent, so turning ads off denies both.
        val night = ad && nightSwitch.isChecked
        val results = ArrayList<PushConsentResult>()
        if (fromAction && !ad) {
            results.add(push.unsubscribeFromAction())
            if (before[PushConsentKind.PUSH_NIGHT] == true) results.add(push.setPushConsent(night = false))
        } else {
            val adChange = ad.takeIf { before[PushConsentKind.PUSH_AD] != it }
            val nightChange = night.takeIf { before[PushConsentKind.PUSH_NIGHT] != it }
            if (adChange != null || nightChange != null) results.add(push.setPushConsent(ad = adChange, night = nightChange))
        }
        val notices = results.filter { it.recorded }.flatMap { it.notices }
        if (notices.isEmpty()) return finish()
        AlertDialog.Builder(this)
            .setTitle(R.string.msgmcp_consent_result_title)
            .setMessage(notices.joinToString("\n"))
            .setPositiveButton(R.string.msgmcp_consent_result_ok) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun text(value: String, sizeSp: Float) = TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setPadding(0, 0, 0, dp(12))
    }

    private fun rowParams() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(12) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_FROM_UNSUBSCRIBE_ACTION = "com.msgmcp.push.FROM_UNSUBSCRIBE_ACTION"

        /** The consent screen; apps open it from their settings menu with the default arguments. */
        fun intent(context: Context, fromUnsubscribeAction: Boolean = false): Intent =
            Intent(context, MsgmcpConsentActivity::class.java)
                .putExtra(EXTRA_FROM_UNSUBSCRIBE_ACTION, fromUnsubscribeAction)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
