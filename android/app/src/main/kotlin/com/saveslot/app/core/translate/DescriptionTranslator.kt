package com.saveslot.app.core.translate

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * English → Ukrainian translation of game descriptions, entirely on the device.
 *
 * ML Kit downloads the language model (~30 MB) the first time and keeps it; after that translation
 * works offline and the text is never sent anywhere. Paragraphs are translated one by one — the
 * model handles sentence-sized input best and long input slowly.
 */
class DescriptionTranslator {

    private val mutex = Mutex()
    private var translator: Translator? = null

    suspend fun translate(text: String): String = mutex.withLock {
        val client = translator ?: Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.ENGLISH)
                .setTargetLanguage(TranslateLanguage.UKRAINIAN)
                .build(),
        ).also { translator = it }
        client.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
        text.split(PARAGRAPH_BREAK)
            .map { paragraph ->
                if (paragraph.isBlank()) paragraph else client.translate(paragraph.trim()).await()
            }
            .joinToString("\n\n")
    }

    companion object {
        private val PARAGRAPH_BREAK = Regex("\\n\\s*\\n")

        /**
         * Whether a description is in a Latin-script language and so worth offering a translation
         * for. Counted over letters so numbers, names and punctuation do not tip the balance.
         */
        fun needsTranslation(text: String): Boolean {
            var latin = 0
            var cyrillic = 0
            for (char in text) {
                when (Character.UnicodeScript.of(char.code)) {
                    Character.UnicodeScript.LATIN -> latin++
                    Character.UnicodeScript.CYRILLIC -> cyrillic++
                    else -> Unit
                }
            }
            return latin >= 40 && latin > cyrillic * 3
        }
    }
}

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { continuation.resume(it) }
    addOnFailureListener { continuation.resumeWithException(it) }
    addOnCanceledListener { continuation.cancel() }
}
