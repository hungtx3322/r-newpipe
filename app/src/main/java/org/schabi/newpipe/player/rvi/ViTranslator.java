package org.schabi.newpipe.player.rvi;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.util.concurrent.TimeUnit;

/** On-device translation to Vietnamese with ML Kit (free, offline after a one-time download). */
final class ViTranslator {
    @Nullable
    private Translator translator;
    @Nullable
    private String sourceLang;
    private boolean downloading = false;
    /** Called on the worker thread when a language pack must be downloaded first. */
    @Nullable
    Runnable onDownloadStart;

    /** @return false if the language cannot be translated on device */
    boolean prepare(@Nullable final String languageTag) throws Exception {
        final String lang = languageTag == null || languageTag.isEmpty()
                ? TranslateLanguage.ENGLISH
                : TranslateLanguage.fromLanguageTag(languageTag.split("-")[0]);
        if (lang == null) {
            return false; // ML Kit has no model for this language
        }
        if (translator != null && lang.equals(sourceLang)) {
            return true;
        }
        close();
        sourceLang = lang;
        downloading = !Tasks.await(com.google.mlkit.common.model.RemoteModelManager.getInstance()
                .isModelDownloaded(new com.google.mlkit.nl.translate.TranslateRemoteModel
                        .Builder(lang).build()), 30, TimeUnit.SECONDS);
        if (downloading && onDownloadStart != null) {
            onDownloadStart.run();
        }
        translator = Translation.getClient(new TranslatorOptions.Builder()
                .setSourceLanguage(lang)
                .setTargetLanguage(TranslateLanguage.VIETNAMESE)
                .build());
        // one-time model download (~30 MB per language), later uses are offline
        Tasks.await(translator.downloadModelIfNeeded(new DownloadConditions.Builder().build()),
                5, TimeUnit.MINUTES);
        return true;
    }

    @NonNull
    String translate(@NonNull final String text) throws Exception {
        if (translator == null) {
            return text;
        }
        return Tasks.await(translator.translate(text), 20, TimeUnit.SECONDS);
    }

    void close() {
        if (translator != null) {
            translator.close();
            translator = null;
        }
    }
}
