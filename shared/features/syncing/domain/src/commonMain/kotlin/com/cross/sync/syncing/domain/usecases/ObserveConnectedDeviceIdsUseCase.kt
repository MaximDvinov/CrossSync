package com.cross.sync.syncing.domain.usecases

import com.cross.sync.syncing.domain.repository.ClipboardServer
import kotlinx.coroutines.flow.StateFlow

class ObserveConnectedDeviceIdsUseCase(
    private val server: ClipboardServer,
) {
    operator fun invoke(): StateFlow<Set<String>> = server.observeConnectedDeviceIds()
}
