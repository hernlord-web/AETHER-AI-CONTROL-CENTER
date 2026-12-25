package com.aether.controlcenter.ui.vm

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.aether.controlcenter.AetherApplication
import com.aether.controlcenter.AppGraph

@Composable
fun rememberGraph(): AppGraph {
    val ctx = LocalContext.current.applicationContext
    return (ctx as AetherApplication).graph
}

class SimpleFactory<T : ViewModel>(private val creator: () -> T) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <VM : ViewModel> create(modelClass: Class<VM>): VM {
        val instance = creator()
        require(modelClass.isInstance(instance)) { "Unknown ViewModel class ${modelClass.name}" }
        return instance as VM
    }

    @Suppress("UNCHECKED_CAST")
    override fun <VM : ViewModel> create(modelClass: Class<VM>, extras: androidx.lifecycle.viewmodel.CreationExtras): VM {
        return create(modelClass)
    }
}

@Composable
inline fun <reified VM : ViewModel> graphViewModel(crossinline create: (AppGraph, Application) -> VM): VM {
    val app = LocalContext.current.applicationContext as Application
    val graph = (app as AetherApplication).graph
    val factory = remember { SimpleFactory { create(graph, app) } }
    return androidx.lifecycle.viewmodel.compose.viewModel(factory = factory)
}
