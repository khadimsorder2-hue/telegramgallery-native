package com.md.clouddrive

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import org.drinkless.tdlib.TdApi

/**
 * Premium login: animated gradient background, glass card, step flow
 * (phone -> code -> password) with step indicator dots.
 */
class LoginActivity : AppCompatActivity() {

    private lateinit var phoneInput: EditText
    private lateinit var codeInput: EditText
    private lateinit var passwordInput: EditText
    private lateinit var phoneLayout: LinearLayout
    private lateinit var codeLayout: LinearLayout
    private lateinit var passwordLayout: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var nextBtn: Button
    private lateinit var progress: ProgressBar
    private lateinit var stepTitle: TextView
    private lateinit var stepDesc: TextView
    private lateinit var dot1: View
    private lateinit var dot2: View
    private lateinit var dot3: View
    private lateinit var card: View
    private var awaitingPassword = false
    private var gradientAnim: ValueAnimator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        setContentView(R.layout.activity_login)

        phoneLayout = findViewById(R.id.phoneLayout)
        codeLayout = findViewById(R.id.codeLayout)
        passwordLayout = findViewById(R.id.passwordLayout)
        phoneInput = findViewById(R.id.phoneInput)
        codeInput = findViewById(R.id.codeInput)
        passwordInput = findViewById(R.id.passwordInput)
        statusText = findViewById(R.id.statusText)
        nextBtn = findViewById(R.id.nextBtn)
        progress = findViewById(R.id.loginProgress)
        stepTitle = findViewById(R.id.stepTitle)
        stepDesc = findViewById(R.id.stepDesc)
        dot1 = findViewById(R.id.dot1)
        dot2 = findViewById(R.id.dot2)
        dot3 = findViewById(R.id.dot3)
        card = findViewById(android.R.id.content)
        phoneInput.inputType = InputType.TYPE_CLASS_PHONE
        startGradient()
        animateCardIn()

        // auto-advance on code input
        codeInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if ((s?.length ?: 0) >= 5 && codeLayout.visibility == View.VISIBLE && !nextBtn.isEnabled.not()) {
                    // let user tap Next (some codes differ in length)
                }
            }
        })

        Td.init(applicationContext)
        Td.addUpdateHandler(::onUpdate)

        nextBtn.setOnClickListener { onNext() }
    }

    /** Slow premium animated gradient (blue -> violet -> teal loop). */
    private fun startGradient() {
        val c1 = Color.parseColor("#1B2A4A")
        val c2 = Color.parseColor("#2A1B4A")
        val c3 = Color.parseColor("#0E2A3A")
        val v = findViewById<View>(R.id.gradView)
        val anim = ValueAnimator.ofFloat(0f, 1f)
        anim.duration = 12000
        anim.repeatCount = ValueAnimator.INFINITE
        anim.repeatMode = ValueAnimator.REVERSE
        anim.addUpdateListener { an ->
            val f = an.animatedValue as Float
            val start = ArgbEvaluator().evaluate(f * 0.5f, c1, c2) as Int
            val end = ArgbEvaluator().evaluate(f, c1, c3) as Int
            val gd = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(start, end)
            )
            v.background = gd
        }
        anim.start()
        gradientAnim = anim
    }

    private fun animateCardIn() {
        val content = card as? android.view.ViewGroup ?: return
        val child = content.getChildAt(0) ?: return
        child.alpha = 0f
        child.translationY = 60f
        child.animate().alpha(1f).translationY(0f)
            .setDuration(500).setInterpolator(DecelerateInterpolator(1.2f)).start()
    }

    override fun onDestroy() {
        super.onDestroy()
        gradientAnim?.cancel()
        Td.removeUpdateHandler(::onUpdate)
    }

    private fun onUpdate(obj: TdApi.Object) {
        if (obj !is TdApi.UpdateAuthorizationState) return
        when (val st = obj.authorizationState) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> { /* handled in Td.init */ }
            is TdApi.AuthorizationStateWaitPhoneNumber -> runOnUiThread {
                showStep(1); setBusy(false); statusText.text = ""
            }
            is TdApi.AuthorizationStateWaitCode -> runOnUiThread {
                showStep(2); setBusy(false)
                statusText.text = ""
                stepTitle.setText(R.string.login_step_code)
                stepDesc.setText(R.string.login_step_code_desc)
                if (st.codeInfo?.type is TdApi.AuthenticationCodeTypeTelegramMessage) {
                    statusText.text = getString(R.string.code_via_telegram)
                }
            }
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation -> runOnUiThread {
                showStep(1); setBusy(false)
                stepTitle.setText(R.string.login_step_qr)
                stepDesc.setText(R.string.login_step_qr_desc)
                statusText.text = st.link
            }
            is TdApi.AuthorizationStateWaitPassword -> runOnUiThread {
                awaitingPassword = true
                showStep(3); setBusy(false)
                stepTitle.setText(R.string.login_step_password)
                stepDesc.text = getString(R.string.enter_password, st.passwordHint ?: "")
            }
            is TdApi.AuthorizationStateReady -> runOnUiThread {
                setBusy(false)
                Td.removeUpdateHandler(::onUpdate)
                startActivity(Intent(this, MainActivity::class.java))
                finish()
            }
            is TdApi.AuthorizationStateClosed, is TdApi.AuthorizationStateClosing -> {}
            is TdApi.AuthorizationStateLoggingOut -> runOnUiThread {
                statusText.setText(R.string.logging_out)
            }
            else -> {}
        }
    }

    private fun showStep(n: Int) {
        phoneLayout.visibility = if (n == 1) View.VISIBLE else View.GONE
        codeLayout.visibility = if (n == 2) View.VISIBLE else View.GONE
        passwordLayout.visibility = if (n == 3) View.VISIBLE else View.GONE
        dot1.setBackgroundResource(if (n >= 1) R.drawable.dot_active else R.drawable.dot_inactive)
        dot2.setBackgroundResource(if (n >= 2) R.drawable.dot_active else R.drawable.dot_inactive)
        dot3.setBackgroundResource(if (n >= 3) R.drawable.dot_active else R.drawable.dot_inactive)
        if (n == 1) {
            stepTitle.setText(R.string.login_step_phone)
            stepDesc.setText(R.string.login_step_phone_desc)
        }
    }

    private fun setBusy(b: Boolean) {
        progress.visibility = if (b) View.VISIBLE else View.GONE
        nextBtn.isEnabled = !b
        nextBtn.alpha = if (b) 0.6f else 1f
    }

    private fun onNext() {
        when {
            passwordLayout.visibility == View.VISIBLE -> {
                setBusy(true)
                Td.send(TdApi.CheckAuthenticationPassword(passwordInput.text.toString())) { obj ->
                    runOnUiThread {
                        setBusy(false)
                        if (obj is TdApi.Error) statusText.text = obj.message
                    }
                }
            }
            codeLayout.visibility == View.VISIBLE -> {
                val code = codeInput.text.toString().trim()
                if (code.isEmpty()) return
                setBusy(true)
                Td.send(TdApi.CheckAuthenticationCode(code)) { obj ->
                    runOnUiThread {
                        setBusy(false)
                        if (obj is TdApi.Error) statusText.text = obj.message
                    }
                }
            }
            else -> {
                var phone = phoneInput.text.toString().trim()
                if (phone.isEmpty()) return
                if (!phone.startsWith("+")) phone = "+$phone"
                setBusy(true)
                val settings = TdApi.PhoneNumberAuthenticationSettings()
                settings.allowFlashCall = false
                settings.allowMissedCall = false
                settings.isCurrentPhoneNumber = false
                settings.hasUnknownPhoneNumber = false
                settings.allowSmsRetrieverApi = false
                val req = TdApi.SetAuthenticationPhoneNumber()
                req.phoneNumber = phone
                req.settings = settings
                Td.send(req) { obj ->
                    runOnUiThread {
                        setBusy(false)
                        if (obj is TdApi.Error) statusText.text = obj.message
                    }
                }
            }
        }
    }
}
