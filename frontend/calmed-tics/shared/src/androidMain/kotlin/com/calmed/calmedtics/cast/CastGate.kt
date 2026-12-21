package com.calmed.calmedtics.cast

import java.util.concurrent.Executor

// Local policy for the API 24 crash, independent of the application's minSdk.
internal fun canLoadCast(sdk: Int, servicesReady: () -> Boolean): Boolean =
    sdk > 24 && servicesReady()

// An old Dynamite module can throw from inside the SDK's submitted runnable
// before completing its Task. Guard that boundary as well as the initial call.
internal class CastLoadExecutor(
    private val worker: Executor,
    private val failed: (Throwable) -> Unit
) : Executor {
    override fun execute(command: Runnable) {
        worker.execute { castOperation(failed) { command.run() } }
    }
}

internal inline fun castOperation(failed: (Throwable) -> Unit, operation: () -> Unit) {
    try {
        operation()
    } catch (failure: Exception) {
        failed(failure)
    } catch (failure: LinkageError) {
        failed(failure)
    }
}
