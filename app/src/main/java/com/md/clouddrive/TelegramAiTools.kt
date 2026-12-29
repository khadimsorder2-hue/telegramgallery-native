package com.md.clouddrive

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.drinkless.tdlib.TdApi
import java.io.File

/**
 * Telegram Native AI & Smart File AI Hub (v26.0):
 * - Telegram Native TranslateText (Bengali, English, Hindi, Arabic) for captions & extracted text
 * - Telegram Native RecognizeSpeech for voice / video notes
 * - On-device ML Kit Smart Photo Auto-Caption & OCR -> 1-tap Telegram AI Translate or Apply Caption
 */
object TelegramAiTools {

    fun showFileAiSheet(
        activity: Activity,
        chatId: Long,
        item: Media.Item,
        localFilePath: String?,
        isLocalMode: Boolean,
        onCaptionUpdated: (String) -> Unit
    ) {
        val opts = mutableListOf<PremiumSheet.OptionItem>()
        val actions = mutableListOf<() -> Unit>()

        // 1. Telegram Native AI Translate (Caption or Custom Text)
        if (item.caption.isNotBlank()) {
            opts.add(PremiumSheet.OptionItem(
                "Telegram AI Translate Caption",
                "Translate caption to Bengali, English, Hindi or Arabic",
                "🌐"
            ))
            actions.add { promptTranslateText(activity, item.caption, "Translated Caption") }
        }

        // 2. Telegram Native AI Voice / Speech-to-Text
        if (!isLocalMode && (item.voice != null || item.videoNote != null)) {
            opts.add(PremiumSheet.OptionItem(
                "Telegram AI Speech-to-Text",
                "Transcribe voice / video message using Telegram AI",
                "🎙️"
            ))
            actions.add { runTelegramSpeechRecognition(activity, chatId, item.messageId) }
        }

        // 3. Photo Smart AI Auto-Caption & OCR + Telegram AI Translate
        if ((item.isPhoto || item.isImageDocument) && !localFilePath.isNullOrEmpty() && File(localFilePath).exists()) {
            opts.add(PremiumSheet.OptionItem(
                "AI Extract Text + Translate",
                "OCR text from photo & translate via Telegram AI",
                "📝"
            ))
            actions.add { runOcrAndTranslate(activity, localFilePath) }

            if (!isLocalMode) {
                opts.add(PremiumSheet.OptionItem(
                    "AI Smart Auto-Caption",
                    "Detect scene/objects & save as Telegram caption",
                    "✨"
                ))
                actions.add { runSmartAutoCaption(activity, chatId, item.messageId, localFilePath, onCaptionUpdated) }
            }
        }

        // 4. Universal Telegram AI Quick Translator
        opts.add(PremiumSheet.OptionItem(
            "Telegram AI Quick Translator",
            "Translate any text with Telegram's built-in AI",
            "🤖"
        ))
        actions.add {
            PremiumSheet.showInput(
                activity,
                "Telegram AI Translate",
                "Paste or type text to translate via Telegram AI",
                "Enter text…",
                item.caption.ifBlank { item.fileName() },
                "Translate"
            ) { txt ->
                if (txt.isNotBlank()) promptTranslateText(activity, txt, "Telegram AI Translation")
            }
        }

        PremiumSheet.showOptions(
            activity,
            "Telegram AI & Smart Tools",
            item.fileName(),
            "✨",
            opts
        ) { which ->
            actions.getOrNull(which)?.invoke()
        }
    }

    fun promptTranslateText(activity: Activity, sourceText: String, title: String) {
        val langs = listOf(
            "bn" to "🇧🇩 Bengali (বাংলা)",
            "en" to "🇬🇧 English",
            "hi" to "🇮🇳 Hindi (हिन्दी)",
            "ar" to "🇸🇦 Arabic (العربية)"
        )
        PremiumSheet.showOptions(
            activity,
            "Translate via Telegram AI",
            "Choose target language",
            "🌐",
            langs.map { PremiumSheet.OptionItem(it.second, null, "🗣️") }
        ) { which ->
            val code = langs[which].first
            PremiumToast.make(activity, "Translating via Telegram AI…", Toast.LENGTH_SHORT).show()
            Thread {
                val req = TdApi.TranslateText().apply {
                    text = TdApi.FormattedText(sourceText.take(4000), emptyArray())
                    toLanguageCode = code
                }
                val res = Td.sendSync(req, 20)
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (res is TdApi.FormattedText && !res.text.isNullOrBlank()) {
                        PremiumSheet.showConfirm(
                            activity,
                            title,
                            res.text,
                            "🌐",
                            "Copy Text",
                            isDanger = false
                        ) {
                            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText(title, res.text))
                            PremiumToast.make(activity, R.string.copied, Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        val err = (res as? TdApi.Error)?.message ?: "Telegram AI translate unavailable"
                        PremiumToast.make(activity, err, Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
    }

    private fun runTelegramSpeechRecognition(activity: Activity, chatId: Long, messageId: Long) {
        PremiumToast.make(activity, "Requesting Telegram AI transcription…", Toast.LENGTH_SHORT).show()
        Thread {
            val res = Td.sendSync(TdApi.RecognizeSpeech().apply {
                this.chatId = chatId
                this.messageId = messageId
            }, 25)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (res is TdApi.Error) {
                    PremiumToast.make(activity, res.message ?: "Telegram Premium may be required for speech AI", Toast.LENGTH_LONG).show()
                } else {
                    PremiumToast.make(activity, "Telegram AI speech recognition started!", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }


    private fun decodeSafeBitmap(path: String, maxSide: Int = 2048): android.graphics.Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / (sample * 2) >= maxSide) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IllegalStateException("Decode failed")
    }

    private fun runOcrAndTranslate(activity: Activity, path: String) {
        PremiumToast.make(activity, "Extracting text with AI…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val bmp = decodeSafeBitmap(path)
                val image = InputImage.fromBitmap(bmp, 0)
                val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                recognizer.process(image)
                    .addOnSuccessListener { result ->
                        bmp.recycle()
                        val text = result.text.trim()
                        if (activity.isFinishing || activity.isDestroyed) return@addOnSuccessListener
                        if (text.isEmpty()) {
                            PremiumToast.make(activity, "No readable text found in photo", Toast.LENGTH_SHORT).show()
                            return@addOnSuccessListener
                        }
                        PremiumSheet.showOptions(
                            activity,
                            "Extracted Text (${text.length} chars)",
                            text.take(280),
                            "📝",
                            listOf(
                                PremiumSheet.OptionItem("Translate via Telegram AI", "Bengali, English, Hindi or Arabic", "🌐"),
                                PremiumSheet.OptionItem("Copy Full Text", "Copy to clipboard", "📋")
                            )
                        ) { which ->
                            if (which == 0) {
                                promptTranslateText(activity, text, "Translated Photo Text")
                            } else {
                                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("OCR", text))
                                PremiumToast.make(activity, R.string.copied, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    .addOnFailureListener {
                        if (!bmp.isRecycled) bmp.recycle()
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            PremiumToast.make(activity, "OCR failed", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .addOnCompleteListener {
                        try { recognizer.close() } catch (_: Exception) {}
                    }
            } catch (_: Exception) {
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        PremiumToast.make(activity, "Could not analyze photo", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }.start()
    }

    private fun runSmartAutoCaption(
        activity: Activity,
        chatId: Long,
        messageId: Long,
        path: String,
        onCaptionUpdated: (String) -> Unit
    ) {
        PremiumToast.make(activity, "Analyzing photo with AI…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val bmp = decodeSafeBitmap(path)
                val image = InputImage.fromBitmap(bmp, 0)
                val labeler = ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
                labeler.process(image)
                    .addOnSuccessListener { labels ->
                        bmp.recycle()
                        val tags = labels.filter { it.confidence >= 0.65f }.take(5).map { "#${it.text.replace(" ", "")}" }
                        val suggested = if (tags.isNotEmpty()) tags.joinToString(" ") else "#Photo"
                        if (activity.isFinishing || activity.isDestroyed) return@addOnSuccessListener
                        PremiumSheet.showInput(
                            activity,
                            "AI Smart Auto-Caption",
                            "Review & save to Telegram",
                            "Caption…",
                            suggested,
                            "Save Caption"
                        ) { finalCap ->
                            Thread {
                                val res = Td.sendSync(TdApi.EditMessageCaption().apply {
                                    this.chatId = chatId
                                    this.messageId = messageId
                                    this.caption = TdApi.FormattedText(finalCap, emptyArray())
                                }, 15)
                                activity.runOnUiThread {
                                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                                    if (res is TdApi.Error) {
                                        PremiumToast.make(activity, res.message ?: "Failed to save caption", Toast.LENGTH_SHORT).show()
                                    } else {
                                        onCaptionUpdated(finalCap)
                                        PremiumToast.make(activity, R.string.caption_updated, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }.start()
                        }
                    }
                    .addOnFailureListener {
                        bmp.recycle()
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            PremiumToast.make(activity, "AI labeling failed", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .addOnCompleteListener { try { labeler.close() } catch (_: Exception) {} }
            } catch (_: Exception) {}
        }.start()
    }
}
