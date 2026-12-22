package com.example.mangatranslator.v2

/**
 * Starter contract for decoupling OverlayService from authentication and providers.
 * Move this file into the app's actual package after confirming its namespace.
 */
data class TranslationRequest(
    val text: String,
    val sourceLanguage: String,
    val targetLanguage: String,
)

data class TranslationResult(
    val text: String,
    val provider: String,
)

sealed interface TranslationError {
    data object NotAuthenticated : TranslationError
    data object NetworkUnavailable : TranslationError
    data class ProviderFailure(val message: String) : TranslationError
}

interface TranslationProvider {
    suspend fun translate(request: TranslationRequest): Result<TranslationResult>
}

/**
 * Select BYOK/local/cloud at the application layer. OverlayService should depend
 * on TranslationProvider, not on Supabase Auth or a specific AI SDK.
 */
