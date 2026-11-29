package com.synccast.app.ui

sealed class Screen {
    object Home : Screen()
    object Host : Screen()
    object Join : Screen()
}
