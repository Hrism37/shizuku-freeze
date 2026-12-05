package com.example.freeze.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object TimeFormat {
    private val formatter = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())

    fun format(millis: Long): String = formatter.format(Date(millis))

    fun now(): Long = System.currentTimeMillis()
}
