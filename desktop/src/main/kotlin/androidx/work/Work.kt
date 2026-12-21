package androidx.work

import android.content.Context
import java.util.concurrent.TimeUnit

// Desktop stand-in for the few WorkManager parts the shared Recap.kt names (the phone's monthly recap notice). Nothing
// is lined up on the desktop through these: desktop.replay.ReplayNotices times the recap's notice while Prism is open.

class Data(private val values: Map<String, Any?>) {
    fun getString(key: String): String? = values[key] as? String
}

fun workDataOf(vararg pairs: Pair<String, Any?>): Data = Data(pairs.toMap())

class WorkerParameters(val inputData: Data = Data(emptyMap()))

abstract class CoroutineWorker(context: Context, params: WorkerParameters) {
    val applicationContext: Context = context.applicationContext
    val inputData: Data = params.inputData
    abstract suspend fun doWork(): Result

    sealed class Result {
        object Success : Result()
        companion object { fun success(): Result = Success }
    }
}

typealias ListenableWorker = CoroutineWorker

enum class ExistingWorkPolicy { KEEP, REPLACE }

class OneTimeWorkRequest internal constructor()

class OneTimeWorkRequestBuilder<T : CoroutineWorker> {
    @Suppress("UNUSED_PARAMETER") fun setInitialDelay(delay: Long, unit: TimeUnit) = this
    @Suppress("UNUSED_PARAMETER") fun setInputData(data: Data) = this
    fun build() = OneTimeWorkRequest()
}

/** Never runs anything: the desktop's jobs run while Prism is open (desktop.replay.ReplayNotices). */
class WorkManager private constructor() {
    @Suppress("UNUSED_PARAMETER") fun enqueueUniqueWork(name: String, policy: ExistingWorkPolicy, request: OneTimeWorkRequest) {}
    companion object {
        @Suppress("UNUSED_PARAMETER") fun getInstance(context: Context) = WorkManager()
    }
}
