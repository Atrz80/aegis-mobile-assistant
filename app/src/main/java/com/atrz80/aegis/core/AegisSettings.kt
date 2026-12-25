package com.atrz80.aegis.core

/**
 * User settings (pure Kotlin; persisted by the Android layer in
 * SharedPreferences). Sanitised on load so corrupt stored values can never
 * produce a broken configuration.
 *
 * [languageTag]: "" = device default, else a BCP-47 tag ("es-ES", "en-US")
 * handed to the speech recogniser. [batteryGuard]: stop burst-loop on low
 * battery. [speakConfirmations]: spoken "Stored./Guardado." feedback.
 */
data class AegisSettings(
    val languageTag: String = "",
    val batteryGuard: Boolean = true,
    val speakConfirmations: Boolean = true,
    val debugEnabled: Boolean = false,
) {
    fun sanitized(): AegisSettings = copy(
        languageTag = languageTag.trim().take(MAX_TAG_CHARS)
            .takeIf { it.matches(TAG_PATTERN) } ?: "",
    )

    companion object {
        const val MAX_TAG_CHARS = 16
        private val TAG_PATTERN = Regex("""[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*""")

        fun fromStored(languageTag: String?, batteryGuard: Boolean?, speak: Boolean?, debug: Boolean? = null): AegisSettings =
            AegisSettings(
                languageTag = languageTag ?: "",
                batteryGuard = batteryGuard ?: true,
                speakConfirmations = speak ?: true,
                debugEnabled = debug ?: false,
            ).sanitized()
    }
}

/** Spoken feedback lines, localised to the command's language. */
object Feedback {
    fun stored(lang: CommandLanguage) = when (lang) {
        CommandLanguage.ES -> "Guardado."
        CommandLanguage.JA -> "保存しました。"
        CommandLanguage.EN -> "Stored."
    }
    fun delegated(lang: CommandLanguage, ok: Boolean): String = when {
        lang == CommandLanguage.JA && ok -> "委任しました。"
        lang == CommandLanguage.JA -> "委任できませんでした。キューに残ります。"
        lang == CommandLanguage.ES && ok -> "Delegado."
        lang == CommandLanguage.ES -> "No se pudo delegar. Queda en cola."
        ok -> "Delegated."
        else -> "Delegation failed. It stays queued."
    }
    fun reminderSet(lang: CommandLanguage) = when (lang) {
        CommandLanguage.ES -> "Te avisaré."
        CommandLanguage.JA -> "お知らせします。"
        CommandLanguage.EN -> "I'll remind you."
    }
    fun notFound(lang: CommandLanguage) = when (lang) {
        CommandLanguage.ES -> "No encuentro nada sobre eso."
        CommandLanguage.JA -> "見つかりませんでした。"
        CommandLanguage.EN -> "I found nothing about that."
    }
    fun lowBattery(lang: CommandLanguage = CommandLanguage.EN) =
        when (lang) {
            CommandLanguage.ES -> "Batería baja. Dejo de escuchar."
            CommandLanguage.JA -> "バッテリーが少ないため、聞き取りを止めます。"
            CommandLanguage.EN -> "Battery low. Stopping listening."
        }

    /** One-line delegated-task status, e.g. "2 queued, 5 dispatched, 1 failed." */
    fun taskStatus(counts: Map<TaskStatus, Int>, lang: CommandLanguage): String {
        val queued = counts[TaskStatus.QUEUED] ?: 0
        val dispatched = counts[TaskStatus.DISPATCHED] ?: 0
        val done = counts[TaskStatus.DONE] ?: 0
        val failed = counts[TaskStatus.FAILED] ?: 0
        if (queued + dispatched + done + failed == 0) {
            return when (lang) {
                CommandLanguage.ES -> "No hay tareas delegadas."
                CommandLanguage.JA -> "委任タスクはありません。"
                CommandLanguage.EN -> "No delegated tasks."
            }
        }
        return if (lang == CommandLanguage.JA) {
            "キュー $queued 件、送信済み $dispatched 件、完了 $done 件、失敗 $failed 件。"
        } else if (lang == CommandLanguage.ES) {
            "$queued en cola, $dispatched enviadas, $done hechas, $failed fallidas."
        } else {
            "$queued queued, $dispatched dispatched, $done done, $failed failed."
        }
    }
}
