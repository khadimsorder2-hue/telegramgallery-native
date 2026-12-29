package com.md.clouddrive

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.*
import android.telephony.TelephonyManager
import android.text.Editable
import android.text.TextWatcher
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.util.Locale
import androidx.core.view.WindowCompat
import org.drinkless.tdlib.TdApi

/**
 * Clean Material 3 native Telegram login flow (v6.0):
 * - Immediately redirects to MainActivity if TDLib session is already authorized
 * - Supports phone -> code -> 2FA cloud password with IME Done submit,
 *   password visibility toggle, error styling, and change-number reset
 */
class LoginActivity : AppCompatActivity() {

    data class CountryItem(val flag: String, val name: String, val iso: String, val code: String)

    private val countries = listOf(
        CountryItem("🇧🇩", "Bangladesh", "BD", "+880"),
        CountryItem("🇮🇳", "India", "IN", "+91"),
        CountryItem("🇵🇰", "Pakistan", "PK", "+92"),
        CountryItem("🇺🇸", "United States", "US", "+1"),
        CountryItem("🇬🇧", "United Kingdom", "GB", "+44"),
        CountryItem("🇸🇦", "Saudi Arabia", "SA", "+966"),
        CountryItem("🇦🇪", "United Arab Emirates", "AE", "+971"),
        CountryItem("🇲🇾", "Malaysia", "MY", "+60"),
        CountryItem("🇸🇬", "Singapore", "SG", "+65"),
        CountryItem("🇶🇦", "Qatar", "QA", "+974"),
        CountryItem("🇰🇼", "Kuwait", "KW", "+965"),
        CountryItem("🇴🇲", "Oman", "OM", "+968"),
        CountryItem("🇧🇭", "Bahrain", "BH", "+973"),
        CountryItem("🇨🇦", "Canada", "CA", "+1"),
        CountryItem("🇦🇺", "Australia", "AU", "+61"),
        CountryItem("🇩🇪", "Germany", "DE", "+49"),
        CountryItem("🇫🇷", "France", "FR", "+33"),
        CountryItem("🇮🇹", "Italy", "IT", "+39"),
        CountryItem("🇪🇸", "Spain", "ES", "+34"),
        CountryItem("🇳🇱", "Netherlands", "NL", "+31"),
        CountryItem("🇵🇹", "Portugal", "PT", "+351"),
        CountryItem("🇹🇷", "Turkey", "TR", "+90"),
        CountryItem("🇮🇩", "Indonesia", "ID", "+62"),
        CountryItem("🇵🇭", "Philippines", "PH", "+63"),
        CountryItem("🇹🇭", "Thailand", "TH", "+66"),
        CountryItem("🇻🇳", "Vietnam", "VN", "+84"),
        CountryItem("🇳🇵", "Nepal", "NP", "+977"),
        CountryItem("🇱🇰", "Sri Lanka", "LK", "+94"),
        CountryItem("🇲🇻", "Maldives", "MV", "+960"),
        CountryItem("🇲🇲", "Myanmar", "MM", "+95"),
        CountryItem("🇯🇵", "Japan", "JP", "+81"),
        CountryItem("🇰🇷", "South Korea", "KR", "+82"),
        CountryItem("🇨🇳", "China", "CN", "+86"),
        CountryItem("🇭🇰", "Hong Kong", "HK", "+852"),
        CountryItem("🇷🇺", "Russia", "RU", "+7"),
        CountryItem("🇺🇦", "Ukraine", "UA", "+380"),
        CountryItem("🇵🇱", "Poland", "PL", "+48"),
        CountryItem("🇸🇪", "Sweden", "SE", "+46"),
        CountryItem("🇳🇴", "Norway", "NO", "+47"),
        CountryItem("🇨🇭", "Switzerland", "CH", "+41"),
        CountryItem("🇧🇷", "Brazil", "BR", "+55"),
        CountryItem("🇲🇽", "Mexico", "MX", "+52"),
        CountryItem("🇦🇷", "Argentina", "AR", "+54"),
        CountryItem("🇿🇦", "South Africa", "ZA", "+27"),
        CountryItem("🇪🇬", "Egypt", "EG", "+20"),
        CountryItem("🇳🇬", "Nigeria", "NG", "+234"),
        CountryItem("🇰🇪", "Kenya", "KE", "+254"),
        CountryItem("🇳🇿", "New Zealand", "NZ", "+64"),
        CountryItem("🇮🇪", "Ireland", "IE", "+353"),
        CountryItem("🇯🇴", "Jordan", "JO", "+962")
    )

    private var selectedCountry = countries[0]
    private lateinit var countryCodeBtn: TextView
    private lateinit var phoneInput: EditText
    private lateinit var codeInput: EditText
    private lateinit var passwordInput: EditText
    private lateinit var togglePassBtn: ImageButton
    private lateinit var phoneLayout: LinearLayout
    private lateinit var codeLayout: LinearLayout
    private lateinit var passwordLayout: LinearLayout
    private lateinit var qrLayout: LinearLayout
    private lateinit var qrImageView: ImageView
    private lateinit var qrLoginBtn: TextView
    private lateinit var statusText: TextView
    private lateinit var nextBtn: Button
    private lateinit var changePhoneBtn: TextView
    private lateinit var progress: ProgressBar
    private lateinit var stepBadgeText: TextView
    private lateinit var stepTitle: TextView
    private lateinit var stepDesc: TextView
    private lateinit var dot1: View
    private lateinit var dot2: View
    private lateinit var dot3: View
    private var navigated = false
    private var passVisible = false

    private val authHandler: (TdApi.Object) -> Unit = { obj -> onUpdate(obj) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        window.statusBarColor = Color.parseColor("#070B12")
        window.navigationBarColor = Color.parseColor("#070B12")
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        Td.init(applicationContext)
        if (Td.hasSession) {
            goToMain()
            return
        }

        setContentView(R.layout.activity_login)
        window.decorView.post { UiPolish.polishTree(window.decorView) }

        phoneLayout = findViewById(R.id.phoneLayout)
        codeLayout = findViewById(R.id.codeLayout)
        passwordLayout = findViewById(R.id.passwordLayout)
        qrLayout = findViewById(R.id.qrLayout)
        qrImageView = findViewById(R.id.qrImageView)
        qrLoginBtn = findViewById(R.id.qrLoginBtn)
        qrLoginBtn.setOnClickListener {
            setBusy(true)
            showStatus(getString(R.string.connecting_telegram), false)
            Td.send(TdApi.RequestQrCodeAuthentication(LongArray(0))) { obj ->
                runOnUiThread {
                    setBusy(false)
                    if (obj is TdApi.Error) showStatus(obj.message, true)
                }
            }
        }
        countryCodeBtn = findViewById(R.id.countryCodeBtn)
        phoneInput = findViewById(R.id.phoneInput)
        detectDefaultCountry()
        countryCodeBtn.setOnClickListener { showCountryPicker() }
        codeInput = findViewById(R.id.codeInput)
        passwordInput = findViewById(R.id.passwordInput)
        togglePassBtn = findViewById(R.id.togglePassBtn)
        statusText = findViewById(R.id.statusText)
        nextBtn = findViewById(R.id.nextBtn)
        changePhoneBtn = findViewById(R.id.changePhoneBtn)
        progress = findViewById(R.id.loginProgress)
        stepBadgeText = findViewById(R.id.stepBadgeText)
        stepTitle = findViewById(R.id.stepTitle)
        stepDesc = findViewById(R.id.stepDesc)
        dot1 = findViewById(R.id.dot1)
        dot2 = findViewById(R.id.dot2)
        dot3 = findViewById(R.id.dot3)
        phoneInput.inputType = InputType.TYPE_CLASS_PHONE

        // Password show/hide toggle
        togglePassBtn.setOnClickListener {
            passVisible = !passVisible
            passwordInput.inputType = if (passVisible) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            passwordInput.setSelection(passwordInput.text?.length ?: 0)
            togglePassBtn.setColorFilter(if (passVisible) 0xFF2AABEE.toInt() else 0x88FFFFFF.toInt())
        }

        // IME Done key submits automatically
        val imeSubmit = TextView.OnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                onNext()
                true
            } else false
        }
        phoneInput.setOnEditorActionListener(imeSubmit)
        codeInput.setOnEditorActionListener(imeSubmit)
        passwordInput.setOnEditorActionListener(imeSubmit)

        changePhoneBtn.setOnClickListener {
            setBusy(true)
            Td.destroy()
            Td.init(applicationContext)
            Td.addUpdateHandler(authHandler)
            showStep(1)
            setBusy(false)
            statusText.text = ""
        }

        setBusy(true)
        statusText.text = getString(R.string.connecting_telegram)

        val content = findViewById<View>(android.R.id.content)
        content.alpha = 0f
        content.animate().alpha(1f).setDuration(260)
            .setInterpolator(DecelerateInterpolator()).start()

        Td.addUpdateHandler(authHandler)
        nextBtn.setOnClickListener { onNext() }

        Td.send(TdApi.GetAuthorizationState()) { obj ->
            if (obj is TdApi.AuthorizationState) {
                handleAuthState(obj)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        Td.removeUpdateHandler(authHandler)
    }

    private fun goToMain() {
        if (navigated) return
        navigated = true
        Td.removeUpdateHandler(authHandler)
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun onUpdate(obj: TdApi.Object) {
        if (obj is TdApi.UpdateAuthorizationState) {
            handleAuthState(obj.authorizationState)
        }
    }

    private fun handleAuthState(st: TdApi.AuthorizationState) {
        when (st) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {}
            is TdApi.AuthorizationStateWaitPhoneNumber -> runOnUiThread {
                showStep(1)
                setBusy(false)
                showStatus("", false)
            }
            is TdApi.AuthorizationStateWaitCode -> runOnUiThread {
                showStep(2)
                setBusy(false)
                stepTitle.setText(R.string.login_step_code)
                stepDesc.setText(R.string.login_step_code_desc)
                val msg = if (st.codeInfo?.type is TdApi.AuthenticationCodeTypeTelegramMessage) {
                    getString(R.string.code_via_telegram)
                } else ""
                showStatus(msg, false)
            }
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation -> runOnUiThread {
                showStep(4)
                setBusy(false)
                stepTitle.setText(R.string.login_step_qr)
                stepDesc.setText(R.string.login_step_qr_desc)
                renderQrBitmap(st.link)
                showStatus("", false)
            }
            is TdApi.AuthorizationStateWaitPassword -> runOnUiThread {
                showStep(3)
                setBusy(false)
                stepTitle.setText(R.string.login_step_password)
                stepDesc.text = getString(R.string.enter_password, st.passwordHint ?: "")
                showStatus("", false)
            }
            is TdApi.AuthorizationStateReady -> runOnUiThread {
                setBusy(false)
                goToMain()
            }
            is TdApi.AuthorizationStateLoggingOut -> runOnUiThread {
                showStatus(getString(R.string.logging_out), false)
            }
            else -> {}
        }
    }

    private fun showStatus(msg: String, isError: Boolean) {
        statusText.text = msg
        statusText.setTextColor(if (isError) 0xFFFF6B6B.toInt() else 0xCCFFFFFF.toInt())
    }

    private fun showStep(n: Int) {
        phoneLayout.visibility = if (n == 1) View.VISIBLE else View.GONE
        codeLayout.visibility = if (n == 2) View.VISIBLE else View.GONE
        passwordLayout.visibility = if (n == 3) View.VISIBLE else View.GONE
        qrLayout.visibility = if (n == 4) View.VISIBLE else View.GONE
        qrLoginBtn.visibility = if (n == 1) View.VISIBLE else View.GONE
        nextBtn.visibility = if (n == 4) View.GONE else View.VISIBLE
        changePhoneBtn.visibility = if (n > 1) View.VISIBLE else View.GONE

        dot1.setBackgroundColor(if (n >= 1) 0xFF2AABEE.toInt() else 0x26FFFFFF)
        dot2.setBackgroundColor(if (n >= 2) 0xFF2AABEE.toInt() else 0x26FFFFFF)
        dot3.setBackgroundColor(if (n >= 3) 0xFF2AABEE.toInt() else 0x26FFFFFF)

        stepBadgeText.text = when (n) {
            2 -> getString(R.string.login_step_label_2)
            3 -> getString(R.string.login_step_label_3)
            else -> getString(R.string.login_step_label_1)
        }
        if (n == 1) {
            stepTitle.setText(R.string.login_step_phone)
            stepDesc.setText(R.string.login_step_phone_desc)
        }
    }

    private fun setBusy(b: Boolean) {
        progress.visibility = if (b) View.VISIBLE else View.GONE
        nextBtn.isEnabled = !b
        nextBtn.alpha = if (b) 0.55f else 1f
    }

    private fun onNext() {
        when {
            passwordLayout.visibility == View.VISIBLE -> {
                setBusy(true)
                Td.send(TdApi.CheckAuthenticationPassword(passwordInput.text.toString())) { obj ->
                    runOnUiThread {
                        setBusy(false)
                        if (obj is TdApi.Error) showStatus(obj.message, true)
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
                        if (obj is TdApi.Error) showStatus(obj.message, true)
                    }
                }
            }
            else -> {
                val rawInput = phoneInput.text.toString().trim().replace(" ", "").replace("-", "")
                if (rawInput.isEmpty()) return
                val phone = if (rawInput.startsWith("+")) {
                    rawInput
                } else {
                    val localDigits = rawInput.trimStart('0')
                    "${selectedCountry.code}$localDigits"
                }
                val guardErr = TelegramSafetyGuard.checkAndRecordLoginOtp(this)
                if (guardErr != null) {
                    showStatus(guardErr, true)
                    return
                }
                setBusy(true)
                val settings = TdApi.PhoneNumberAuthenticationSettings().apply {
                    allowFlashCall = false
                    allowMissedCall = false
                    isCurrentPhoneNumber = false
                    hasUnknownPhoneNumber = false
                    allowSmsRetrieverApi = false
                }
                val req = TdApi.SetAuthenticationPhoneNumber().apply {
                    phoneNumber = phone
                    this.settings = settings
                }
                Td.send(req) { obj ->
                    runOnUiThread {
                        setBusy(false)
                        if (obj is TdApi.Error) showStatus(obj.message, true)
                    }
                }
            }
        }
    }

    private fun detectDefaultCountry() {
        val iso = try {
            val tm = getSystemService(TELEPHONY_SERVICE) as? TelephonyManager
            (tm?.networkCountryIso?.ifBlank { tm.simCountryIso } ?: Locale.getDefault().country)
                .uppercase(Locale.US)
        } catch (_: Exception) {
            Locale.getDefault().country.uppercase(Locale.US)
        }
        selectedCountry = countries.firstOrNull { it.iso.equals(iso, true) } ?: countries[0]
        updateCountryBtn()
    }

    private fun updateCountryBtn() {
        countryCodeBtn.text = "${selectedCountry.flag} ${selectedCountry.code} ▾"
    }

    private fun showCountryPicker() {
        val d = resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val (dlg, body, _) = PremiumSheet.create(
            this,
            getString(R.string.select_country_code),
            "Search by country name or dial code",
            "🌍"
        )

        val search = EditText(this).apply {
            hint = getString(R.string.search_country_hint)
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(0x88FFFFFF.toInt())
            setBackgroundResource(R.drawable.bg_input_premium)
            setPadding((14 * d).toInt(), (11 * d).toInt(), (14 * d).toInt(), (11 * d).toInt())
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * d).toInt() }
        }
        body.addView(search)

        val filtered = countries.toMutableList()
        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@LoginActivity)
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (360 * d).toInt()
            )
        }

        class CountryVH(val row: LinearLayout, val flagTv: TextView, val nameTv: TextView, val codeTv: TextView) : RecyclerView.ViewHolder(row)

        val adapter = object : RecyclerView.Adapter<CountryVH>() {
            override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): CountryVH {
                val row = LinearLayout(this@LoginActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_surface_card)
                    setPadding(pad, (11 * d).toInt(), pad, (11 * d).toInt())
                    layoutParams = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT,
                        RecyclerView.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (7 * d).toInt() }
                }
                val flagTv = TextView(this@LoginActivity).apply {
                    textSize = 20f
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = (12 * d).toInt() }
                }
                val nameTv = TextView(this@LoginActivity).apply {
                    textSize = 14.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val codeTv = TextView(this@LoginActivity).apply {
                    textSize = 12.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(0xFF2AABEE.toInt())
                    setBackgroundResource(R.drawable.bg_pill_button_tonal)
                    setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
                }
                row.addView(flagTv)
                row.addView(nameTv)
                row.addView(codeTv)
                return CountryVH(row, flagTv, nameTv, codeTv)
            }

            override fun getItemCount(): Int = filtered.size

            override fun onBindViewHolder(h: CountryVH, pos: Int) {
                val c = filtered[pos]
                h.flagTv.text = c.flag
                h.nameTv.text = c.name
                h.codeTv.text = c.code
                h.row.setOnClickListener {
                    selectedCountry = c
                    updateCountryBtn()
                    dlg.dismiss()
                }
            }
        }
        rv.adapter = adapter
        body.addView(rv)

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = (s ?: "").toString().trim().lowercase(Locale.US)
                filtered.clear()
                if (q.isEmpty()) filtered.addAll(countries)
                else filtered.addAll(countries.filter {
                    it.name.lowercase(Locale.US).contains(q) ||
                    it.code.contains(q) ||
                    it.iso.lowercase(Locale.US).contains(q)
                })
                adapter.notifyDataSetChanged()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        dlg.show()
    }

    private fun renderQrBitmap(link: String) {
        try {
            val size = 512
            val matrix = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, size, size)
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
            for (x in 0 until size) {
                for (y in 0 until size) {
                    bmp.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
                }
            }
            qrImageView.setImageBitmap(bmp)
        } catch (_: Exception) {}
    }
}
