package com.stomo.builder.i18n

import java.util.Locale

enum class StomoLanguage(val code: String) {
    PT("pt"),
    EN("en"),
    ES("es");

    companion object {
        fun current(): StomoLanguage = when (Locale.getDefault().language.lowercase(Locale.ROOT)) {
            "pt" -> PT
            "es" -> ES
            else -> EN
        }
    }
}

internal fun stomoTr(pt: String, en: String, es: String): String = when (StomoLanguage.current()) {
    StomoLanguage.PT -> pt
    StomoLanguage.EN -> en
    StomoLanguage.ES -> es
}

internal fun stomoScriptLang(): String = StomoLanguage.current().code
