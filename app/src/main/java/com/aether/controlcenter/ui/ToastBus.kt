package com.aether.controlcenter.ui

import kotlinx.coroutines.flow.MutableSharedFlow

object ToastBus {
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 32)
}
