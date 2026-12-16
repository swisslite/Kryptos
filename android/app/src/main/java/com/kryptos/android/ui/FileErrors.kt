package com.kryptos.android.ui

import com.kryptos.android.R
import com.kryptos.android.core.CipherException
import com.kryptos.android.core.FileDamagedException
import com.kryptos.android.core.FileTooLargeException
import com.kryptos.android.files.NoSpaceException
import com.kryptos.android.signal.FileForgottenException
import com.kryptos.android.signal.NoSessionForContactException
import com.kryptos.android.signal.PreKeyUnavailableException
import com.kryptos.android.signal.StorageUnavailableException
import com.kryptos.android.store.SecureStore
import java.io.IOException

internal fun fileError(failure: Throwable, sending: Boolean): Int = when {
    failure is NoSessionForContactException -> R.string.session_lost
    failure is PreKeyUnavailableException -> R.string.decrypt_prekey_used
    failure is StorageUnavailableException -> R.string.storage_unavailable
    failure is NoSpaceException -> R.string.file_no_space
    failure is FileTooLargeException -> R.string.file_too_large
    failure is FileForgottenException -> R.string.file_missing
    failure is CipherException && failure.kind == CipherException.Kind.UNSUPPORTED_FORMAT -> R.string.msg_newer_version
    runCatching { SecureStore.keysLocked() }.getOrDefault(false) -> R.string.storage_unavailable
    sending -> R.string.file_encrypt_failed
    failure is FileDamagedException || failure is IOException -> R.string.file_damaged
    else -> R.string.decrypt_failed
}
