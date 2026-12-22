package com.livetranslator.app

/** Never pass captions, addresses or API keys to these functions. */
internal object Log {
    private const val TAG = "LiveTranslator"

    fun e(message: String, error: Throwable) {
        android.util.Log.e(TAG, message, error)
    }

    fun w(message: String, error: Throwable) {
        android.util.Log.w(TAG, message, error)
    }
}
