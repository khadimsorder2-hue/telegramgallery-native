package com.md.clouddrive

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.drinkless.tdlib.TdApi

class LoginActivity : AppCompatActivity() {

    private lateinit var phoneInput: EditText
    private lateinit var codeInput: EditText
    private lateinit var passwordInput: EditText
    private lateinit var phoneLayout: LinearLayout
    private lateinit var codeLayout: LinearLayout
    private lateinit var passwordLayout: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var nextBtn: Button
    private var awaitingPassword = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)
        title = getString(R.string.login_title)

        phoneLayout = findViewById(R.id.phoneLayout)
        codeLayout = findViewById(R.id.codeLayout)
        passwordLayout = findViewById(R.id.passwordLayout)
        phoneInput = findViewById(R.id.phoneInput)
        codeInput = findViewById(R.id.codeInput)
        passwordInput = findViewById(R.id.passwordInput)
        statusText = findViewById(R.id.statusText)
        nextBtn = findViewById(R.id.nextBtn)

        phoneInput.inputType = InputType.TYPE_CLASS_PHONE

        Td.init(applicationContext)
        Td.addUpdateHandler(::onUpdate)

        nextBtn.setOnClickListener { onNext() }
    }

    override fun onDestroy() {
        super.onDestroy()
        Td.removeUpdateHandler(::onUpdate)
    }

    private fun onUpdate(obj: TdApi.Object) {
        if (obj !is TdApi.UpdateAuthorizationState) return
        when (val st = obj.authorizationState) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> { /* handled in Td.init */ }
            is TdApi.AuthorizationStateWaitPhoneNumber -> runOnUiThread {
                show(R.id.phoneLayout); statusText.text = ""
            }
            is TdApi.AuthorizationStateWaitCode -> runOnUiThread {
                show(R.id.codeLayout); statusText.text = getString(R.string.enter_code)
            }
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation -> runOnUiThread {
                show(R.id.phoneLayout); statusText.text = st.link
            }
            is TdApi.AuthorizationStateWaitPassword -> runOnUiThread {
                awaitingPassword = true
                show(R.id.passwordLayout)
                statusText.text = getString(R.string.enter_password, st.passwordHint ?: "")
            }
            is TdApi.AuthorizationStateReady -> runOnUiThread {
                Td.removeUpdateHandler(::onUpdate)
                startActivity(Intent(this, MainActivity::class.java))
                finish()
            }
            is TdApi.AuthorizationStateClosed, is TdApi.AuthorizationStateClosing -> {}
            is TdApi.AuthorizationStateLoggingOut -> runOnUiThread { statusText.text = getString(R.string.logging_out) }
            else -> {}
        }
    }

    private fun show(layoutId: Int) {
        phoneLayout.visibility = if (layoutId == R.id.phoneLayout) View.VISIBLE else View.GONE
        codeLayout.visibility = if (layoutId == R.id.codeLayout) View.VISIBLE else View.GONE
        passwordLayout.visibility = if (layoutId == R.id.passwordLayout) View.VISIBLE else View.GONE
    }

    private fun onNext() {
        nextBtn.isEnabled = false
        statusText.text = getString(R.string.please_wait)
        when {
            passwordLayout.visibility == View.VISIBLE -> {
                val pw = passwordInput.text.toString()
                Td.send(TdApi.CheckAuthenticationPassword(pw)) { nextBtn.isEnabled = true }
            }
            codeLayout.visibility == View.VISIBLE -> {
                val code = codeInput.text.toString().trim()
                Td.send(TdApi.CheckAuthenticationCode(code)) { obj ->
                    nextBtn.isEnabled = true
                    if (obj is TdApi.Error) statusText.text = (obj as TdApi.Error).message
                }
            }
            else -> {
                var phone = phoneInput.text.toString().trim()
                if (phone.isNotEmpty() && !phone.startsWith("+")) phone = "+$phone"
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
                    nextBtn.isEnabled = true
                    if (obj is TdApi.Error) statusText.text = "${(obj as TdApi.Error).code}: ${(obj as TdApi.Error).message}"
                }
            }
        }
    }
}
