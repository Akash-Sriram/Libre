package app.libre.extensions

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

fun runCatchingIO(block: suspend () -> Unit) = ioScope.launch {
    runCatching {
        block.invoke()
    }
}